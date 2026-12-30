package hu.gergoimre.selfaccounting.app.bank

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import java.math.BigDecimal
import java.util.UUID

/**
 * The invoice list says of each invoice what the bank rows paying it have covered: nothing, part
 * of it (and how much is still unpaid), or all of it. All names and numbers are invented.
 */
class InvoiceUnpaidIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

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

    /** Status and unpaid amount ("-" when unknown) of the invoice numbered [number] in the list. */
    private fun payment(number: String): Pair<String, String?> {
        val body =
            mockMvc
                .get("/api/v1/invoices") { param("size", "100") }
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val status = JsonPath.read<List<String>>(body, "$.items[?(@.invoiceNumber == '$number')].payment.status").single()
        val unpaid = JsonPath.read<List<Any?>>(body, "$.items[?(@.invoiceNumber == '$number')].payment.unpaid.amount").singleOrNull()
        val currency = JsonPath.read<List<Any?>>(body, "$.items[?(@.invoiceNumber == '$number')].payment.unpaid.currency").singleOrNull()
        currency?.let { it shouldBe "HUF" }
        return status to (unpaid as String?)?.let(::BigDecimal)?.stripTrailingZeros()?.toPlainString()
    }

    @Test
    fun `an invoice nothing pays is unpaid in full, one paid in part says what is left, and one paid in full has nothing left`() {
        invoices.importFromSource(TestInvoices.sale("EX-41", "2026-11-02", 100_000, 27_000), "test")
        invoices.importFromSource(TestInvoices.sale("EX-42", "2026-11-03", 100_000, 27_000), "test")
        invoices.importFromSource(TestInvoices.purchase("EC-43", "2026-11-04", 10_000, 2_700, supplier = "Example Cloud Kft"), "test")
        settle()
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
                        TOPUP,Current,2026-11-10 10:00:00,2026-11-10 10:00:05,Payment from Example Payer Zrt,50000,0,HUF,COMPLETED,50000
                        CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,Example Cloud Kft,-12700.00,0.00,HUF,COMPLETED,37300.00
                        """.trimIndent().toByteArray(),
                    ),
                )
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
        val part = rowId("Payment from Example Payer Zrt")
        mockMvc
            .patch("/api/v1/bank-transactions/$part") {
                ifMatch(mockMvc.bankTransactionETag(part))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"REVENUE","invoiceId":"${id("EX-41")}","remember":false}"""
            }.andExpect { status { isOk() } }
        settle()

        payment("EX-42") shouldBe ("UNPAID" to "127000")
        payment("EX-41") shouldBe ("PART_PAID" to "77000")
        payment("EC-43") shouldBe ("PAID" to "0")
    }
}
