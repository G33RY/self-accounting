package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.core.Books.OWN
import hu.gergoimre.selfaccounting.core.Books.eur
import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection.INBOUND
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.MnbRateSeries
import hu.gergoimre.selfaccounting.core.fx.RateLookup
import hu.gergoimre.selfaccounting.core.fx.VatFxElection
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/** Goods bought from a supplier in another member state become self-assessed lines dated by Áfa tv. 63. § (1). */
class GoodsPurchaseLinesTest {
    private val classifier = InvoiceClassifier(OWN, RuleBook.DEFAULT)
    private val fx =
        FxConverter(
            MnbRateSeries(listOf(eur("2026-10-20", "385.00"), eur("2026-11-09", "391.50"), eur("2026-11-20", "393.00"))),
            VatFxElection.MNB,
        )

    /** Goods supplied on [supplied], invoiced on [issued], to our community VAT number, with no VAT. */
    private fun goods(
        supplied: String,
        issued: String,
        rate: String? = "0.27",
    ) = invoice(
        "DE-500",
        INBOUND,
        "Example Werkzeug GmbH",
        "DE",
        listOf(item("1000.00", rate = rate, kind = SupplyKind.GOODS)),
        currency = "EUR",
    ).copy(issueDate = d(issued), taxPointDate = d(supplied), partnerCommunityVatNumber = "DE 123456789")

    private fun convert(invoice: InvoiceFacts): VatLineBuild =
        VatLines.convert(classifier.classify(invoice, SupplierMemory.EMPTY), fx, SupplierMemory.EMPTY, RuleBook.DEFAULT)

    @Test
    fun `an acquisition invoiced before the 15th of the next month is taxed on the invoice's issue date at that day's rate`() {
        // Áfa tv. 63. § (1): the invoice is issued on 9 November, before 15 November; 80. § (1) a): that day's rate.
        val build = convert(goods(supplied = "2026-11-06", issued = "2026-11-09"))

        build.issues.shouldBeEmpty()
        val line = build.lines.single()
        line.treatment shouldBe VatTreatment.EU_GOODS_PURCHASE
        line.taxPoint shouldBe d("2026-11-09")
        line.netHuf shouldBe huf(391_500)
        line.rate shouldBe bd("0.27")
        line.vatHuf shouldBe huf(0)
        line.counterpartyEuVatNumber shouldBe "DE123456789"
    }

    @Test
    fun `an acquisition invoiced after the 15th of the next month is taxed on that 15th at that day's rate`() {
        // Supplied on 20 October, invoiced on 20 November: the tax is due on 15 November (63. § (1)),
        // converted at the rate in force then, the one published on 9 November (80. § (1) a)).
        val build = convert(goods(supplied = "2026-10-20", issued = "2026-11-20"))

        val line = build.lines.single()
        line.taxPoint shouldBe d("2026-11-15")
        line.netHuf shouldBe huf(391_500)
    }

    @Test
    fun `the exchange rate of an acquisition is dated by section 80 (1) a), not by the supply date`() {
        val invoice = goods(supplied = "2026-10-20", issued = "2026-11-20")

        val lookup = fx.vatRate(invoice, invoice.items.single(), goodsAcquisition = true)

        val found = lookup.shouldBeInstanceOf<RateLookup.Found>()
        found.rate.date shouldBe d("2026-11-09")
        found.neededFor shouldBe d("2026-11-15")
        found.basis.english shouldContain "80. § (1), https://net.jogtar.hu/jogszabaly?docid=a0700127.tv a)"
    }

    @Test
    fun `an acquisition without the Hungarian rate of its goods blocks instead of assuming 27 percent`() {
        val build = convert(goods(supplied = "2026-11-06", issued = "2026-11-09", rate = null))

        build.lines.shouldBeEmpty()
        build.issues.onEach { it.hu() }.map { it.code } shouldBe listOf("VAT_RATE_MISSING")
        build.issues.single().blocking shouldBe true
    }

    @Test
    fun `an acquisition at a rate Hungary does not have blocks`() {
        val build = convert(goods(supplied = "2026-11-06", issued = "2026-11-09", rate = "0.19"))

        build.lines.shouldBeEmpty()
        build.issues.map { it.code } shouldBe listOf("VAT_RATE_UNSUPPORTED")
    }
}
