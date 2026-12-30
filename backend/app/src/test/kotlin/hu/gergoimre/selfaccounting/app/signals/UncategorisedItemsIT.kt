package hu.gergoimre.selfaccounting.app.signals

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.bank.bankTransactionETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.util.UUID

/**
 * The "items wait for a category" alert counts what holds a return back until the owner decides:
 * invoices whose VAT treatment is not decided and incoming money nobody knows the kind of. It follows
 * the owner's answers: a smaller count replaces the alert without a second message, none closes it.
 */
class UncategorisedItemsIT : IntegrationTest() {
    @Autowired lateinit var signals: SignalService

    @Autowired lateinit var invoices: InvoiceService

    @BeforeEach
    fun profileInvoiceAndStatement() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        // A classified purchase whose data the owner has not confirmed yet: it waits for a look, not a category.
        invoices.importFromSource(TestInvoices.purchase("EX-101", "2026-11-04", 20_000, 5_400, supplier = "Example Office Kft"), "test")
        jdbc.sql("update invoice set status = 'NEEDS_REVIEW' where invoice_number = 'EX-101'").update()
        val statement =
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            CARD_PAYMENT,Current,2026-11-09 10:00:00,2026-11-09 10:00:05,Example Stationery,-3450.00,0.00,HUF,COMPLETED,96550.00
            TRANSFER,Current,2026-11-16 10:00:00,2026-11-16 10:00:05,Example Partner Bt,48000.00,0.00,HUF,COMPLETED,144550.00
            TRANSFER,Current,2026-11-23 10:00:00,2026-11-23 10:00:05,Another Example Kft,21500.00,0.00,HUF,COMPLETED,166050.00
            """.trimIndent()
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "nov.csv", "text/csv", statement.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun uncategorised() = signals.signals().singleOrNull { it.code == "UNCATEGORISED_ITEMS" }

    /** The counts of the open alerts. */
    private fun openAlertCounts(): List<String?> =
        jdbc
            .sql("select message_params->>'count' from alert where code = 'UNCATEGORISED_ITEMS' and acked_at is null")
            .query(String::class.java)
            .list()

    private fun messagesSent(): Int =
        count("notification n", "exists (select 1 from alert a where n.dedupe_key = 'alert:' || a.id and a.code = 'UNCATEGORISED_ITEMS')")

    private fun answerAbout(payer: String) {
        val question =
            jdbc
                .sql("select id from question where kind = 'BANK_CATEGORY' and status = 'OPEN' and text_params->>'partner' = :p")
                .param("p", payer)
                .query(UUID::class.java)
                .single()
        mockMvc
            .post("/api/v1/questions/$question/answer") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer":"PRIVATE"}"""
            }.andExpect { status { isOk() } }
        settle()
    }

    @Test
    fun `only incoming money of unknown kind and undecided VAT treatments are counted, as what holds the returns back`() {
        val signal = uncategorised()

        signal?.params?.get("count") shouldBe "2"
        signal?.message shouldBe "2 items wait for a category, the oldest from 2026-11-16: the returns they belong to wait for them"
    }

    @Test
    fun `answering about incoming money updates the alert without a second message, and the last answer closes it`() {
        signals.raise()
        openAlertCounts() shouldBe listOf("2")

        answerAbout("Example Partner Bt")

        openAlertCounts() shouldBe listOf("1")
        messagesSent() shouldBe 1

        answerAbout("Another Example Kft")

        openAlertCounts() shouldBe emptyList()
    }

    @Test
    fun `categorising incoming money on the bank page updates the alert`() {
        signals.raise()
        val row = jdbc.sql("select id from bank_transaction where description = 'Example Partner Bt'").query(UUID::class.java).single()

        mockMvc
            .patch("/api/v1/bank-transactions/$row") {
                ifMatch(mockMvc.bankTransactionETag(row))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"PRIVATE","remember":false}"""
            }.andExpect { status { isOk() } }
        settle()

        openAlertCounts() shouldBe listOf("1")
    }
}
