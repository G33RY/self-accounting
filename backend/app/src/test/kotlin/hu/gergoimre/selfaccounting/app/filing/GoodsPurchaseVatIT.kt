package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import java.time.LocalDate
import java.util.UUID

/**
 * Goods bought abroad reach the VAT return through the rows the law gives them: an EU acquisition on the
 * day its tax is determined (Áfa tv. 63. § (1)), import VAT from the customs decision. Every document
 * here is invented.
 */
class GoodsPurchaseVatIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var inputs: FilingInputs

    private val october = LocalDate.parse("2026-10-01") to LocalDate.parse("2026-10-31")
    private val november = LocalDate.parse("2026-11-01") to LocalDate.parse("2026-11-30")

    private fun vat(period: Pair<LocalDate, LocalDate>) = inputs.vatLines(period.first, period.second)

    /** Stores [source], sets [header] (a one-off supply by default) and its one line as the owner would; returns its id. */
    private fun stored(
        source: SourceInvoice,
        line: String,
        header: String = "\"billingKind\":\"ONE_OFF\",",
    ): InvoiceId {
        invoices.importFromSource(source, "test")
        val id = InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
        val url = "/api/v1/invoices/$id"
        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{$header"lines":[$line],"reason":"the owner sets the line as the paper document shows"}"""
            }.andExpect { status { isOk() } }
        return id
    }

    @Test
    fun `EU goods supplied in October but invoiced on 20 November are taxed on 15 November, in November's return`() {
        val source =
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = "DE-2026-118",
                    issue = "2026-11-20",
                    supplier = Triple("Example Werkzeug GmbH", null, "DE"),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(bd(400_000), bd(0), rate = null),
                ).let { it.copy(deliveryDate = LocalDate.parse("2026-10-20"), supplierEuVatNumber = "DE123456789") }
                .let { it.copy(lines = it.lines.map { l -> l.copy(supplyKind = SupplyKind.GOODS) }) }
        // The owner gives the Hungarian rate of the goods, which the supplier's invoice does not show.
        val id =
            stored(
                source,
                """{"vatRate":0.27,"netAmount":"400000","vatAmount":"0","grossAmount":"400000","vatTreatment":"EU_GOODS_PURCHASE"}""",
            )

        vat(october).invoiceIds shouldNotContain id
        val inNovember = vat(november)
        inNovember.invoiceIds shouldContain id
        val line = inNovember.lines.single()
        line.treatment shouldBe VatTreatment.EU_GOODS_PURCHASE
        line.taxPoint shouldBe LocalDate.parse("2026-11-15")
        line.rate.compareTo(bd("0.27")) shouldBe 0
        line.netHuf shouldBe Forint.of(400_000)
        line.counterpartyEuVatNumber shouldBe "DE123456789"
        // The invoice page says so: its supply date is in October, its VAT is due on 15 November.
        mockMvc.get("/api/v1/invoices/$id").andExpect {
            jsonPath("$.supplyDate.date") { value("2026-10-20") }
            jsonPath("$.supplyDate.acquisitionTaxPoint") { value("2026-11-15") }
        }
    }

    @Test
    fun `a customs decision's VAT marked as import VAT and paid that day is a deductible import VAT line of the decision's day`() {
        val decision =
            TestInvoices.source(
                direction = InvoiceDirection.INBOUND,
                number = "VH-2026-000123",
                issue = "2026-11-12",
                supplier = Triple("Example Customs Office", "15555555-2-51", "HU"),
                customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                customerStatus = CustomerVatStatus.DOMESTIC,
                amounts = TestInvoices.Amounts(bd(200_000), bd(54_000), bd("0.27")),
            )
        val id =
            stored(
                decision,
                """{"vatRate":0.27,"netAmount":"200000","vatAmount":"54000","grossAmount":"254000","vatTreatment":"IMPORT_VAT"}""",
                header = "\"paidDate\":\"2026-11-12\",",
            )

        val inNovember = vat(november)
        inNovember.invoiceIds shouldContain id
        val line = inNovember.lines.single()
        line.treatment shouldBe VatTreatment.IMPORT_VAT
        line.taxPoint shouldBe LocalDate.parse("2026-11-12")
        line.netHuf shouldBe Forint.of(200_000)
        line.vatHuf shouldBe Forint.of(54_000)
    }

    @Test
    fun `import VAT of a customs decision paid in December is deducted in December, without asking what the decision bills`() {
        // Áfa tv. 127. § (1) c): the deduction needs the decision and the proof of payment. The owner gives
        // neither the issuer's country nor what the document bills: neither applies to a customs decision.
        val decision =
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = "VH-2026-000124",
                    issue = "2026-11-12",
                    supplier = Triple("Example Customs Office", null, null),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(bd(200_000), bd(54_000), bd("0.27")),
                ).copy(deliveryDate = null)
        val id =
            stored(
                decision,
                """{"vatRate":0.27,"netAmount":"200000","vatAmount":"54000","grossAmount":"254000","vatTreatment":"IMPORT_VAT"}""",
                header = "\"paidDate\":\"2026-12-03\",",
            )

        vat(november).invoiceIds shouldNotContain id
        val line = vat(LocalDate.parse("2026-12-01") to LocalDate.parse("2026-12-31")).lines.single()
        line.treatment shouldBe VatTreatment.IMPORT_VAT
        line.taxPoint shouldBe LocalDate.parse("2026-12-03")
    }
}
