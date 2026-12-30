package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.bank.bankTransactionETag
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * A bank credit the owner was asked "Is it revenue?" about counts as revenue nowhere until answered,
 * and the Overview shows it apart, with its amount, so the year's figure is not silently lower.
 * All names and numbers are invented.
 */
class RevenueAwaitingAnswerIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var inputs: FilingInputs

    @Autowired
    lateinit var profiles: ProfileService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun id(number: String): UUID =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()

    private fun rowId(description: String): UUID =
        jdbc
            .sql("select id from bank_transaction where description = :d")
            .param("d", description)
            .query(UUID::class.java)
            .single()

    /** A sale of HUF 100,000 + 27% VAT, classified by the owner, so a payment of it is revenue. */
    private fun sale(number: String): UUID {
        invoices.importFromSource(TestInvoices.sale(number, "2026-11-02", 100_000, 27_000), "test")
        settle()
        val id = id(number)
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

    private fun importCredit(description: String) {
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
                        TOPUP,Current,2026-11-10 10:00:00,2026-11-10 10:00:05,$description,127000.00,0.00,HUF,COMPLETED,127000.00
                        """.trimIndent().toByteArray(),
                    ),
                )
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun dashboard(): JsonNode =
        json.read(
            mockMvc
                .get("/api/v1/dashboard")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
            JsonNode::class.java,
        )

    private fun JsonNode.amount(): BigDecimal = BigDecimal(this["amount"].asString())

    private fun revenueOfTheYear(): BigDecimal =
        inputs
            .revenue(checkNotNull(profiles.current()).profile, LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-27"))
            .items
            .fold(BigDecimal.ZERO) { sum, item -> sum + item.netAmountHuf.amount }

    @Test
    fun `a credit still asking whether it is revenue counts nowhere as revenue and waits apart with its amount until answered`() {
        val invoice = sale("EX-2026-201")
        val description = "Payment from Example Payer Kft EX-2026-201"
        importCredit(description)
        dashboard()["openQuestions"].toList().map { it["kind"].asString() } shouldContain "BANK_CATEGORY"

        val waiting = dashboard()["year"]
        waiting["revenueYearToDate"].amount().compareTo(BigDecimal.ZERO) shouldBe 0
        waiting["awaitingAnswer"]["count"].asInt() shouldBe 1
        waiting["awaitingAnswer"]["amounts"].toList().map {
            it.amount().stripTrailingZeros().toPlainString() to it["currency"].asString()
        } shouldBe
            listOf("127000" to "HUF")
        revenueOfTheYear().compareTo(BigDecimal.ZERO) shouldBe 0

        val row = rowId(description)
        mockMvc
            .patch("/api/v1/bank-transactions/$row") {
                ifMatch(mockMvc.bankTransactionETag(row))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"REVENUE","invoiceId":"$invoice","remember":false}"""
            }.andExpect { status { isOk() } }
        settle()

        val answered = dashboard()["year"]
        answered["revenueYearToDate"].amount().compareTo(BigDecimal("100000")) shouldBe 0
        answered["awaitingAnswer"]["count"].asInt() shouldBe 0
        answered["awaitingAnswer"]["amounts"].toList().shouldBeEmpty()
        revenueOfTheYear().compareTo(BigDecimal("100000")) shouldBe 0
    }
}
