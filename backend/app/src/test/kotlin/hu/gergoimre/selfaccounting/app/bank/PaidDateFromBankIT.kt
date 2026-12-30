package hu.gergoimre.selfaccounting.app.bank

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import java.time.LocalDate
import java.util.UUID

/**
 * A foreign supplier's invoice that prints no payment day takes it from the bank row that pays it:
 * the day decides the supply date of a prepayment and of money paid before the supply (Áfa tv. 59. §).
 * It never replaces a day printed on the invoice or set by the owner, and it follows the payment when
 * the match appears, moves or goes. Every invoice and payment here is invented.
 */
class PaidDateFromBankIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    private val header = "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance"

    /** A 40,000 HUF invoice of an invented Irish provider issued on 2 November, without a payment day. */
    private fun foreignInvoice(
        number: String,
        dueDate: LocalDate? = LocalDate.parse("2026-11-16"),
    ): InvoiceId {
        invoices.importFromSource(
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = number,
                    issue = "2026-11-02",
                    supplier = Triple("Example Cloud Ltd", null, "IE"),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(bd("40000"), bd(0), rate = null),
                ).copy(supplierEuVatNumber = "IE1234567X", deliveryDate = null, paymentDueDate = dueDate),
            "test",
        )
        return InvoiceId(
            jdbc
                .sql("select id from invoice where invoice_number = :n")
                .param("n", number)
                .query(UUID::class.java)
                .single(),
        )
    }

    private fun patchInvoice(
        id: InvoiceId,
        json: String,
    ) {
        val url = "/api/v1/invoices/$id"
        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = json
            }.andExpect { status { isOk() } }
        settle()
    }

    /** A card payment of 40,000 HUF to the provider booked on [day]. */
    private fun importCardPayment(day: String) {
        val row = "CARD_PAYMENT,Current,$day 08:00:00,$day 09:00:00,Example Cloud Ltd,-40000.00,0.00,HUF,COMPLETED,960000.00"
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "statement.csv", "text/csv", "$header\n$row".toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
    }

    /** The supply date as the invoice page shows it: the date (null while unknown) and the message. */
    private fun supplyDate(id: InvoiceId): Pair<String?, String> {
        val body =
            mockMvc
                .get("/api/v1/invoices/$id")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        return JsonPath.read<String?>(body, "$.supplyDate.date") to JsonPath.read(body, "$.supplyDate.message")
    }

    private fun reasonKeys(id: InvoiceId): List<String?> = invoices.get(id).classificationReasons.map { it.key }

    @Test
    fun `a prepayment that prints no payment day is supplied on the day its bank payment was booked, marked as the bank's`() {
        val id = foreignInvoice("EC-PRE-1")
        patchInvoice(id, """{"billingKind":"PREPAYMENT"}""")
        supplyDate(id).first shouldBe null
        reasonKeys(id) shouldContain "issue.SUPPLY_DATE_UNKNOWN.paidDate"

        importCardPayment("2026-11-03")

        val invoice = invoices.get(id)
        invoice.paidDate shouldBe LocalDate.parse("2026-11-03")
        invoice.fieldSources["paidDate"] shouldBe FieldSource.BANK
        supplyDate(id).first shouldBe "2026-11-03"
        reasonKeys(id) shouldNotContain "issue.SUPPLY_DATE_UNKNOWN.paidDate"
        count("audit_log", "action = 'INVOICE_PAID_DATE_FROM_BANK'") shouldBe 1
    }

    @Test
    fun `a payment day the owner set is kept when the bank payment is matched`() {
        val id = foreignInvoice("EC-PRE-2")
        patchInvoice(id, """{"billingKind":"PREPAYMENT","paidDate":"2026-11-01"}""")

        importCardPayment("2026-11-03")

        val invoice = invoices.get(id)
        invoice.paidDate shouldBe LocalDate.parse("2026-11-01")
        invoice.fieldSources["paidDate"] shouldBe FieldSource.OWNER
    }

    @Test
    fun `when the payment is linked to another invoice instead, the bank's day goes and the supply date waits again`() {
        val id = foreignInvoice("EC-PRE-3")
        patchInvoice(id, """{"billingKind":"PREPAYMENT"}""")
        importCardPayment("2026-11-03")
        val other = foreignInvoice("EC-OTHER")
        val row = jdbc.sql("select id from bank_transaction").query(UUID::class.java).single()

        mockMvc
            .patch("/api/v1/bank-transactions/$row") {
                ifMatch(mockMvc.bankTransactionETag(row))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"BUSINESS_EXPENSE","invoiceId":"$other","remember":false}"""
            }.andExpect { status { isOk() } }
        settle()

        val invoice = invoices.get(id)
        invoice.paidDate shouldBe null
        invoice.fieldSources["paidDate"] shouldBe null
        supplyDate(id).first shouldBe null
        reasonKeys(id) shouldContain "issue.SUPPLY_DATE_UNKNOWN.paidDate"
        invoices.get(other).paidDate shouldBe LocalDate.parse("2026-11-03")
    }

    @Test
    fun `a period billed without a due date still waits for it once paid, and says the payment day does not count`() {
        // Áfa tv. 58. § (1a) keys on the due date agreed, not on the day paid (NAV guide on periodic settlement, V.3).
        val id = foreignInvoice("EC-PER-1", dueDate = null)
        patchInvoice(id, """{"billingKind":"PERIODIC","billingPeriodStart":"2026-11-01","billingPeriodEnd":"2026-11-30"}""")

        importCardPayment("2026-11-03")

        invoices.get(id).paidDate shouldBe LocalDate.parse("2026-11-03")
        val (date, message) = supplyDate(id)
        date shouldBe null
        message shouldContain "payment due date"
        message shouldContain "the day it was paid does not stand in for it"
    }
}
