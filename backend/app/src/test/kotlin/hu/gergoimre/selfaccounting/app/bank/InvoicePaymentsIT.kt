package hu.gergoimre.selfaccounting.app.bank

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.util.UUID

/**
 * A purchase or a sale is paid by one bank row, and one bank row pays one invoice: the "payment
 * found" finding of an invoice names the row booked closest to its issue date within the time an
 * invoice is plausibly paid in, and a row another invoice took is not offered again.
 */
class InvoicePaymentsIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var bankTransactions: BankTransactionService

    private val header = "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance"

    /** Card payments of 12,700 HUF to the supplier on [days] (ISO dates), in that order. */
    private fun importCardPayments(vararg days: String) {
        var balance = 1_000_000
        val rows =
            days.map { day ->
                balance -= 12_700
                "CARD_PAYMENT,Current,$day 08:00:00,$day 09:00:00,Example Cloud Kft,-12700.00,0.00,HUF,COMPLETED,$balance.00"
            }
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "statement.csv", "text/csv", (listOf(header) + rows).joinToString("\n").toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
    }

    /** A monthly 12,700 HUF (10,000 + 2,700 VAT) purchase from Example Cloud issued on [day]. */
    private fun monthlyInvoice(day: String): UUID {
        invoices.importFromSource(TestInvoices.purchase("EC-$day", day, 10_000, 2_700, supplier = "Example Cloud Kft"), "test")
        return jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", "EC-$day")
            .query(UUID::class.java)
            .single()
    }

    /** The booking date of the payment the invoice's checks found, or null when none was. */
    private fun paymentFound(invoiceId: UUID): String? {
        val body =
            mockMvc
                .get("/api/v1/invoices/$invoiceId")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        return JsonPath.read<List<String>>(body, "$.findings[?(@.code == 'BANK_PAYMENT_MATCHES_GROSS')].params.date").singleOrNull()
    }

    @Test
    fun `one card payment is the payment of one monthly invoice only, the one issued closest to it`() {
        val months = listOf("2026-06-12", "2026-07-12", "2026-08-12", "2026-09-12", "2026-10-12").associateWith(::monthlyInvoice)
        importCardPayments("2026-10-13")

        months.mapValues { (_, id) -> paymentFound(id) } shouldBe
            mapOf(
                "2026-06-12" to null,
                "2026-07-12" to null,
                "2026-08-12" to null,
                "2026-09-12" to null,
                "2026-10-12" to "2026-10-13",
            )
    }

    @Test
    fun `each monthly invoice is paid by its own month's card payment`() {
        val months = listOf("2026-08-12", "2026-09-12", "2026-10-12").associateWith(::monthlyInvoice)
        importCardPayments("2026-09-14", "2026-10-14")

        months.mapValues { (_, id) -> paymentFound(id) } shouldBe
            mapOf(
                "2026-08-12" to null,
                "2026-09-12" to "2026-09-14",
                "2026-10-12" to "2026-10-14",
            )
    }

    /** The id of the bank row booked on [day]. */
    private fun rowId(day: String): String {
        val body =
            mockMvc
                .get("/api/v1/bank-transactions") { param("from", day) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        return JsonPath.read<List<String>>(body, "$.items[?(@.bookedAt =~ /$day.*/)].id").single()
    }

    /** The payment status and the unpaid amount the invoice list shows. */
    private fun payment(invoiceId: UUID): Pair<String, String> {
        val body =
            mockMvc
                .get("/api/v1/invoices") { param("size", "100") }
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val payment = JsonPath.read<List<Map<String, Any?>>>(body, "$.items[?(@.id == '$invoiceId')].payment").single()
        val unpaid = (payment["unpaid"] as Map<*, *>)["amount"].toString()
        return payment["status"] as String to bd(unpaid).stripTrailingZeros().toPlainString()
    }

    /** How the bank page shows the card payment booked on [day]: status, category and linked invoice. */
    private fun bankRow(day: String): Triple<String, String?, String?> {
        val body =
            mockMvc
                .get("/api/v1/bank-transactions") { param("from", day) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val row = JsonPath.read<List<Map<String, Any?>>>(body, "$.items[?(@.bookedAt =~ /$day.*/)]").single()
        return Triple(row["classificationStatus"] as String, row["category"] as String?, row["invoiceId"] as String?)
    }

    @Test
    fun `the card payment of a purchase is recorded as its payment and asks for no decision`() {
        monthlyInvoice("2026-09-12")
        val october = monthlyInvoice("2026-10-12")
        importCardPayments("2026-10-13")

        bankRow("2026-10-13") shouldBe Triple("CLASSIFIED", "BUSINESS_EXPENSE", october.toString())
    }

    @Test
    fun `a payment imported before its invoice arrived is recorded when the returns are refreshed`() {
        importCardPayments("2026-10-13")
        bankRow("2026-10-13").first shouldBe "NEEDS_REVIEW"
        val october = monthlyInvoice("2026-10-12")

        awaitRun(mockMvc.post("/api/v1/filings/refresh") { idempotencyKey() })

        bankRow("2026-10-13") shouldBe Triple("CLASSIFIED", "BUSINESS_EXPENSE", october.toString())
    }

    @Test
    fun `a payment months after the invoice is not its payment`() {
        val june = monthlyInvoice("2026-06-12")
        importCardPayments("2026-10-13")

        paymentFound(june) shouldBe null
    }

    /** The owner links the bank row booked on [day] to [invoice] as a business expense. */
    private fun linkByOwner(
        day: String,
        invoice: UUID,
    ) {
        val row = UUID.fromString(rowId(day))
        mockMvc
            .patch("/api/v1/bank-transactions/$row") {
                ifMatch(mockMvc.bankTransactionETag(row))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"BUSINESS_EXPENSE","invoiceId":"$invoice","remember":false}"""
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun importCardCharges(vararg charges: Pair<String, String>) {
        var balance = bd("500000")
        val rows =
            charges.map { (day, amount) ->
                balance -= bd(amount)
                "CARD_PAYMENT,Current,$day 08:00:00,$day 09:00:00,Example Shop Kft,-$amount,0.00,HUF,COMPLETED,${balance.toPlainString()}"
            }
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "statement.csv", "text/csv", (listOf(header) + rows).joinToString("\n").toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
    }

    @Test
    fun `a purchase paid by two card charges is paid by both once the owner links each`() {
        invoices.importFromSource(
            TestInvoices.source(
                direction = InvoiceDirection.INBOUND,
                number = "SHOP-7",
                issue = "2026-11-20",
                supplier = Triple("Example Shop Kft", "11111111-2-42", "HU"),
                customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                customerStatus = CustomerVatStatus.DOMESTIC,
                amounts = TestInvoices.Amounts(bd("13808.28"), bd("3728.24"), bd("0.27")),
            ),
            "test",
        )
        val shop = jdbc.sql("select id from invoice where invoice_number = 'SHOP-7'").query(UUID::class.java).single()
        importCardCharges("2026-11-21" to "8310.00", "2026-11-22" to "9226.00")

        linkByOwner("2026-11-21", shop)
        linkByOwner("2026-11-22", shop)

        bankTransactions.linkInvoicePayments()

        bankRow("2026-11-21").third shouldBe shop.toString()
        bankRow("2026-11-22").third shouldBe shop.toString()
        // 17,536.52 − 8,310 − 9,226 leaves 0.52 Ft: paid in full by the owner's decision "Paid when under 1 Ft left".
        payment(shop) shouldBe ("PAID" to "0")
    }

    @Test
    fun `a paid purchase says it was paid by the bank on the day of its latest charge`() {
        val october = monthlyInvoice("2026-10-12")
        importCardPayments("2026-10-13")

        val body =
            mockMvc
                .get("/api/v1/invoices") { param("size", "100") }
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val last = JsonPath.read<List<Map<String, Any?>>>(body, "$.items[?(@.id == '$october')].payment.lastPayment").single()
        (last["via"] to last["date"]) shouldBe ("BANK" to "2026-10-13")
    }

    @Test
    fun `a purchase's page shows whether it is paid`() {
        val september = monthlyInvoice("2026-09-12")
        val october = monthlyInvoice("2026-10-12")
        importCardPayments("2026-10-13")

        pagePayment(october) shouldBe ("PAID" to "0")
        pagePayment(september) shouldBe ("UNPAID" to "12700")
    }

    /** The payment status and the unpaid amount the invoice's own page shows. */
    private fun pagePayment(invoiceId: UUID): Pair<String, String> {
        val body =
            mockMvc
                .get("/api/v1/invoices/$invoiceId")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val payment = JsonPath.read<Map<String, Any?>>(body, "$.payment")
        val unpaid = (payment["unpaid"] as Map<*, *>)["amount"].toString()
        return payment["status"] as String to bd(unpaid).stripTrailingZeros().toPlainString()
    }

    @Test
    fun `a row the app matched to a purchase keeps it when the owner links another row to it too`() {
        val october = monthlyInvoice("2026-10-12")
        importCardPayments("2026-10-13", "2026-10-20")
        bankRow("2026-10-13").third shouldBe october.toString()

        linkByOwner("2026-10-20", october)
        bankTransactions.linkInvoicePayments()

        bankRow("2026-10-13").third shouldBe october.toString()
        bankRow("2026-10-20").third shouldBe october.toString()
    }
}
