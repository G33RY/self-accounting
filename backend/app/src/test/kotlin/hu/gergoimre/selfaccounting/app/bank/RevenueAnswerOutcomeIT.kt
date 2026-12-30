package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import java.util.UUID

/**
 * The owner's words: answering "Revenue (I will link it to an invoice)" on a bank credit saves no
 * link, and nothing says so. After the answer, tell the owner plainly whether the credit was matched
 * to an invoice (which one) or still needs linking, with the way to link it. (invented data)
 */
class RevenueAnswerOutcomeIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    @Test
    fun `a credit answered as revenue that pays a sale names the invoice it pays, on the page and in the message`() {
        val invoice = sale("EX-2026-401")
        val row = importCredit("Payment from Example Payer Kft EX-2026-401", "127000.00")

        paidInvoices(row)["state"].asString() shouldBe "AWAITS_ANSWER"
        answer(row, "REVENUE")

        val outcome = paidInvoices(row)
        outcome["state"].asString() shouldBe "PAYS_INVOICES"
        outcome["invoices"].toList().map { it["id"].asString() to it["invoiceNumber"].asString() } shouldBe
            listOf(invoice.toString() to "EX-2026-401")
        message() shouldContain "pays invoice EX-2026-401"
        message() shouldNotContain "not linked"
    }

    @Test
    fun `a credit answered as revenue that no sale fits says it still needs linking and how to link it`() {
        sale("EX-2026-402")
        val row = importCredit("Transfer Example Payer Kft", "50000.00")

        answer(row, "REVENUE")

        val outcome = paidInvoices(row)
        outcome["state"].asString() shouldBe "NOT_LINKED"
        outcome["invoices"].toList().shouldBeEmpty()
        message() shouldContain "not linked to an invoice yet"
        message() shouldContain "Bank page"
    }

    @Test
    fun `the message is in the owner's language`() {
        setLanguage("hu")
        sale("EX-2026-404")
        val paying = importCredit("Payment from Example Payer Kft EX-2026-404", "127000.00")

        answer(paying, "REVENUE")

        message() shouldContain "EX-2026-404"
        message() shouldContain "számlát fizeti"
    }

    @Test
    fun `a credit answered as not revenue pays no sale and sends no message about linking`() {
        sale("EX-2026-403")
        val row = importCredit("Transfer Example Payer Kft EX-2026-403", "127000.00")

        answer(row, "PRIVATE")

        paidInvoices(row)["state"].asString() shouldBe "NOT_REVENUE"
        count("notification", "dedupe_key like 'revenue-credit:%'") shouldBe 0
    }

    /** A sale of HUF 100,000 + 27% VAT, classified by the owner, so a payment of it is revenue. */
    private fun sale(number: String): UUID {
        invoices.importFromSource(TestInvoices.sale(number, "2026-11-02", 100_000, 27_000), "test")
        settle()
        val id =
            jdbc
                .sql("select id from invoice where invoice_number = :n")
                .param("n", number)
                .query(UUID::class.java)
                .single()
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"vatRate":0.27,"netAmount":100000,"vatAmount":27000,""" +
                    """"grossAmount":127000,"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        return id
    }

    private fun importCredit(
        description: String,
        amount: String,
    ): UUID {
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(
                    MockMultipartFile(
                        "file",
                        "nov.csv",
                        "text/csv",
                        """
                        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
                        TOPUP,Current,2026-11-10 10:00:00,2026-11-10 10:00:05,$description,$amount,0.00,HUF,COMPLETED,$amount
                        """.trimIndent().toByteArray(),
                    ),
                )
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
        return jdbc
            .sql("select id from bank_transaction where description = :d")
            .param("d", description)
            .query(UUID::class.java)
            .single()
    }

    private fun answer(
        row: UUID,
        value: String,
    ) {
        val question =
            jdbc
                .sql("select id from question where kind = 'BANK_CATEGORY' and subject_id = :row and status = 'OPEN'")
                .param("row", row)
                .query(UUID::class.java)
                .single()
        mockMvc
            .post("/api/v1/questions/$question/answer") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer":"$value"}"""
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun paidInvoices(row: UUID): JsonNode =
        json.read(
            mockMvc
                .get("/api/v1/bank-transactions/$row/paid-invoices")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
            JsonNode::class.java,
        )

    private fun setLanguage(language: String) {
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"language":"$language"}"""
            }.andExpect { status { isOk() } }
        settle()
    }

    /** The one message sent about the answered credit. */
    private fun message(): String =
        jdbc
            .sql("select text from notification where dedupe_key like 'revenue-credit:%'")
            .query(String::class.java)
            .single()
}
