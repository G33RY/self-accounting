package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.bank.bankTransactionETag
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.core.Text
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import tools.jackson.databind.JsonNode
import java.util.UUID

/**
 * The owner's words: invoices show a "classified by hand (owner@localhost)" box that looks like an
 * internal label; show who and when in plain words, with no technical account names or ids. (invented data)
 */
class ManualClassificationTextIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Test
    fun `an invoice the owner classified says in plain words that they did it and on which day`() {
        invoices.importFromSource(TestInvoices.sale("EX-2026-0310", "2026-12-02", 100_000, 27_000), "test")
        settle()
        val id =
            jdbc
                .sql("select id from invoice where invoice_number = 'EX-2026-0310'")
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

        reasons("/api/v1/invoices/$id", "en") shouldBe listOf("You classified it by hand on 2026-12-27.")
        reasons("/api/v1/invoices/$id", "hu") shouldBe listOf("Kézzel soroltad be ekkor: 2026-12-27.")
    }

    @Test
    fun `a bank row the owner classified says in plain words that they did it and on which day`() {
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(
                    MockMultipartFile(
                        "file",
                        "dec.csv",
                        "text/csv",
                        """
                        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
                        CARD_PAYMENT,Current,2026-12-03 10:00:00,2026-12-03 10:00:05,Example Bookshop,-5400.00,0.00,HUF,COMPLETED,94600.00
                        """.trimIndent().toByteArray(),
                    ),
                )
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
        val row =
            jdbc
                .sql("select id from bank_transaction where description = 'Example Bookshop'")
                .query(UUID::class.java)
                .single()
        mockMvc
            .patch("/api/v1/bank-transactions/$row") {
                ifMatch(mockMvc.bankTransactionETag(row))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"PRIVATE","remember":false}"""
            }.andExpect { status { isOk() } }

        bankReasons(row, "en") shouldBe listOf("You classified it by hand on 2026-12-27.")
        bankReasons(row, "hu") shouldBe listOf("Kézzel soroltad be ekkor: 2026-12-27.")
    }

    @Test
    fun `a classification stored before the day was kept still names no account`() {
        // What earlier versions stored: the reason with the caller's account and no day.
        val stored = Text("classification.manual", mapOf("actor" to TEST_OWNER), "classified by hand ($TEST_OWNER)")
        invoices.importFromSource(TestInvoices.sale("EX-2026-0311", "2026-12-02", 100_000, 27_000), "test")
        settle()
        val id =
            jdbc
                .sql("select id from invoice where invoice_number = 'EX-2026-0311'")
                .query(UUID::class.java)
                .single()
        jdbc
            .sql("update invoice set classification_reasons = cast(:r as jsonb) where id = :id")
            .param("r", json.write(listOf(stored)))
            .param("id", id)
            .update()

        reasons("/api/v1/invoices/$id", "en") shouldBe listOf("You classified it by hand.")
        reasons("/api/v1/invoices/$id", "hu") shouldBe listOf("Kézzel soroltad be.")
    }

    private fun reasons(
        path: String,
        language: String,
    ): List<String> = read(path, language)["classificationReasons"].toList().map { it["message"].asString() }

    private fun bankReasons(
        row: UUID,
        language: String,
    ): List<String> =
        read("/api/v1/bank-transactions", language)["items"]
            .toList()
            .single { it["id"].asString() == row.toString() }["classificationReasons"]
            .toList()
            .map { it["message"].asString() }

    private fun read(
        path: String,
        language: String,
    ): JsonNode =
        json.read(
            mockMvc
                .get(path) { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
            JsonNode::class.java,
        )
}
