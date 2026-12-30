package hu.gergoimre.selfaccounting.app.nav

import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.nav.NavXml.Line
import hu.gergoimre.selfaccounting.app.nav.NavXml.Summary
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataCodec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * "this is a storno invoice. it dont look likje it can handle it." — the owner's invoice came from NAV
 * with its VAT only per rate (no lineVatData, which NAV's schema allows, XSD minOccurs="0", spec EN
 * p.141), and the app stored 0 VAT on its lines. NAV's per-rate summary VAT is mandatory (EN p.165) and
 * is the VAT NAV checks (ID 890, EN p.353), so the lines carry their share of it.
 */
class NavSummaryVatTest {
    private fun SourceInvoice.vats() = lines.map { it.vatAmount.toPlainString() }

    private fun SourceInvoice.vatHufs() = lines.map { it.vatHuf?.toPlainString() }

    private fun SourceInvoice.codes() = issues.filter { it.blocking }.map { it.code }

    private fun sum(values: List<BigDecimal?>) = values.fold(BigDecimal.ZERO) { a, b -> a + (b ?: BigDecimal.ZERO) }

    private fun source(
        lines: List<Line>,
        summaries: List<Summary>,
        currency: String = "HUF",
        simplified: Boolean = false,
    ): SourceInvoice {
        val xml = NavXml.purchase("INV-2026-0042", "2026-03-10", lines, summaries, currency = currency, simplified = simplified)
        // The fixtures are valid NAV InvoiceData, as NAV would return them.
        InvoiceDataCodec.schemaViolations(xml.toByteArray()).shouldBeEmpty()
        return NavXml.source(xml)
    }

    @Test
    fun `acceptance 1 - two 27 percent lines without line VAT share the summary VAT of 2160 exactly`() {
        val invoice = source(listOf(Line("10000"), Line("-2000.05")), listOf(Summary("7999.95", "2160")))

        invoice.vats() shouldBe listOf("2700.02", "-540.02")
        sum(invoice.lines.map { it.vatAmount }).compareTo(BigDecimal("2160")) shouldBe 0
        invoice.vatHufs() shouldBe listOf("2700.02", "-540.02")
        invoice.codes().shouldBeEmpty()
        invoice.vatAmount.compareTo(BigDecimal("2160")) shouldBe 0
    }

    @Test
    fun `acceptance 2 - a euro invoice splits both the euro and the forint summary VAT, the forint lines summing to vatRateVatAmountHUF`() {
        val invoice =
            source(
                listOf(Line("100.00", netHuf = "39015.00"), Line("-20.00", netHuf = "-7803.00")),
                listOf(Summary("80.00", "21.60", netHuf = "31212.00", vatHuf = "8427.24")),
                currency = "EUR",
            )

        invoice.vats() shouldBe listOf("27.00", "-5.40")
        invoice.vatHufs() shouldBe listOf("10534.05", "-2106.81")
        sum(invoice.lines.map { it.vatHuf }).compareTo(BigDecimal("8427.24")) shouldBe 0
        invoice.codes().shouldBeEmpty()
    }

    @Test
    fun `acceptance 3 - a line with its own VAT keeps it and the other gets the summary minus it`() {
        val invoice = source(listOf(Line("1000", vat = "270"), Line("500")), listOf(Summary("1500", "405")))

        invoice.vats() shouldBe listOf("270", "135")
        invoice.codes().shouldBeEmpty()
    }

    @Test
    fun `acceptance 4 - line nets more than 1 unit away from the summary net block with NAV_LINES_DISAGREE_WITH_SUMMARY`() {
        val invoice = source(listOf(Line("10000"), Line("2000")), listOf(Summary("12002", "3240")))

        invoice.codes() shouldContain "NAV_LINES_DISAGREE_WITH_SUMMARY"
    }

    @Test
    fun `a rate whose lines have no summary row blocks with NAV_VAT_SUMMARY_MISSING`() {
        val invoice = source(listOf(Line("1000"), Line("500", rate = "0.18")), listOf(Summary("1000", "270")))

        invoice.codes() shouldContain "NAV_VAT_SUMMARY_MISSING"
    }

    @Test
    fun `acceptance 5 - an exempt AAM line without VAT data has VAT 0 and no issue (spec errors 71 and 72)`() {
        val aam = "<vatExemption><case>AAM</case><reason>alanyi adómentes</reason></vatExemption>"
        val invoice = source(listOf(Line("5000", rate = aam)), listOf(Summary("5000", "0", rate = aam)))

        invoice.vats() shouldBe listOf("0")
        invoice.issues.shouldBeEmpty()
    }

    @Test
    fun `acceptance 6 - a simplified invoice still blocks with NAV_SIMPLIFIED_INVOICE`() {
        val invoice = source(listOf(Line("1270")), listOf(Summary("1270", "0")), simplified = true)

        invoice.codes() shouldContain "NAV_SIMPLIFIED_INVOICE"
    }

    @Test
    fun `several lines split in proportion to net, the rounding residual going to the largest net, ties to the lowest line`() {
        val invoice = source(listOf(Line("1"), Line("1"), Line("1")), listOf(Summary("3", "0.80")))

        invoice.vats() shouldBe listOf("0.26", "0.27", "0.27")
        invoice.codes().shouldBeEmpty()
    }

    @Test
    fun `a coupon line in a euro invoice takes a negative share and the forint lines still sum to the summary`() {
        val invoice =
            source(
                listOf(Line("10.00", netHuf = "3900.00"), Line("10.00", netHuf = "3900.00"), Line("-3.33", netHuf = "-1298.70")),
                listOf(Summary("16.67", "4.50", netHuf = "6501.30", vatHuf = "1755.35")),
                currency = "EUR",
            )

        invoice.vats() shouldBe listOf("2.70", "2.70", "-0.90")
        sum(invoice.lines.map { it.vatHuf }).compareTo(BigDecimal("1755.35")) shouldBe 0
        invoice.codes().shouldBeEmpty()
    }

    @Test
    fun `a negative rest, when the lines with their own VAT carry more than the summary, is split over the others`() {
        val invoice = source(listOf(Line("1000", vat = "270"), Line("-100"), Line("-100")), listOf(Summary("800", "216")))

        invoice.vats() shouldBe listOf("270", "-27.00", "-27.00")
        sum(invoice.lines.map { it.vatHuf }).compareTo(BigDecimal("216")) shouldBe 0
        invoice.codes().shouldBeEmpty()
    }

    @Test
    fun `lines whose nets sum to zero cannot share a VAT that is not zero, NAV_VAT_SPLIT_AMBIGUOUS`() {
        val invoice = source(listOf(Line("100"), Line("-100")), listOf(Summary("0", "5")))

        invoice.codes() shouldContain "NAV_VAT_SPLIT_AMBIGUOUS"
    }

    @Test
    fun `a share with the opposite sign to its line's net, or above net times rate plus one, is NAV_VAT_SPLIT_AMBIGUOUS`() {
        source(listOf(Line("100"), Line("50")), listOf(Summary("150", "-10"))).codes() shouldContain "NAV_VAT_SPLIT_AMBIGUOUS"
        source(listOf(Line("100")), listOf(Summary("100", "50"))).codes() shouldContain "NAV_VAT_SPLIT_AMBIGUOUS"
    }

    @Test
    fun `an invoice whose lines carry their own VAT is unchanged`() {
        val invoice = source(listOf(Line("1000", vat = "270"), Line("500", vat = "135")), listOf(Summary("1500", "405")))

        invoice.vats() shouldBe listOf("270", "135")
        invoice.codes() shouldNotContain "NAV_LINES_DISAGREE_WITH_SUMMARY"
    }
}
