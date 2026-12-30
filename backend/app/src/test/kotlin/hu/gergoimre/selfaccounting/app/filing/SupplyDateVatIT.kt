package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import java.time.LocalDate
import java.util.UUID

/**
 * A foreign supplier's invoice belongs to the VAT return of its supply date (Áfa tv. 55–59. §), which
 * can fall in a later month than the invoice's own dates. Every invoice here is invented.
 */
class SupplyDateVatIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var inputs: FilingInputs

    private val november = LocalDate.parse("2026-11-01") to LocalDate.parse("2026-11-30")
    private val december = LocalDate.parse("2026-12-01") to LocalDate.parse("2026-12-31")

    /** October's usage from an invented Irish provider, issued 25 November and due 5 December. */
    private fun usageInvoice(billing: String): InvoiceId {
        invoices.importFromSource(
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = "INV-0042",
                    issue = "2026-11-25",
                    supplier = Triple("Example Cloud Ltd", null, "IE"),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(bd("40"), bd(0), rate = null, currency = "EUR"),
                ).copy(supplierEuVatNumber = "IE1234567X", paymentDueDate = LocalDate.parse("2026-12-05")),
            "test",
        )
        val id = InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
        val url = "/api/v1/invoices/$id"
        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{$billing"lines":[{"vatRate":null,"netAmount":"40","vatAmount":"0","grossAmount":"40",""" +
                    """"vatTreatment":"EU_SERVICE_PURCHASE"}]}"""
            }.andExpect { status { isOk() } }
        return id
    }

    private fun vat(period: Pair<LocalDate, LocalDate>) = inputs.vatLines(period.first, period.second)

    @Test
    fun `usage billed after its period and due in the next month is in the return of its due date`() {
        val id =
            usageInvoice(""""billingKind":"PERIODIC","billingPeriodStart":"2026-10-01","billingPeriodEnd":"2026-10-31",""")

        vat(december).invoiceIds shouldContain id
        vat(november).invoiceIds shouldNotContain id
    }

    @Test
    fun `an invoice whose billing kind is unknown blocks the returns its dates touch, and adds to none`() {
        val id = usageInvoice("")

        for (period in listOf(november, december)) {
            val result = vat(period)
            result.invoiceIds.shouldBeEmpty()
            result.issues.single { it.key == "SUPPLY_DATE_UNKNOWN.kind" }.let {
                it.blocking shouldBe true
                it.params["invoiceIds"] shouldBe id.toString()
            }
        }
    }

    @Test
    fun `the invoice page lists an unknown supply date among its problems, on what the invoice bills`() {
        val id = usageInvoice("")

        val body =
            mockMvc
                .get("/api/v1/invoices/$id")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val checks = json.mapper.readTree(body)["checks"]
        val supply = (0 until checks.size()).map { checks[it] }.single { it["code"].asString() == "SUPPLY_DATE_UNKNOWN" }
        supply["field"].asString() shouldBe "billingKind"
        supply["level"].asString() shouldBe "WARNING"
        supply["message"].asString() shouldContain "set what it bills"
    }
}
