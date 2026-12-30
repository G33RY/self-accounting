package hu.gergoimre.selfaccounting.core.fx

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.core.Books.OWN
import hu.gergoimre.selfaccounting.core.Books.eur
import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.InvoiceClassifier
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.VatLines
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.money.money
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.time.LocalDate

class FxTest {
    // Friday 2026-11-06 and Monday 2026-11-09; nothing published over the weekend.
    private val series =
        MnbRateSeries(
            listOf(
                eur("2026-11-06", "390.12"),
                eur("2026-11-09", "391.50"),
                FxRate(CurrencyCode.JPY, d("2026-11-06"), bd("251.30"), unit = 100),
            ),
        )

    private fun found(lookup: RateLookup): RateLookup.Found = lookup.shouldBeInstanceOf<RateLookup.Found>()

    private val euSale =
        invoice(
            "EV-2026-010",
            InvoiceDirection.OUTBOUND,
            "Example GmbH",
            "DE",
            listOf(item("1000.00")),
            issue = "2026-11-10",
            currency = "EUR",
        ).copy(
            partnerCommunityVatNumber = "DE123456789",
            customerVatStatus = CustomerVatStatus.OTHER,
            taxPointDate = LocalDate.parse("2026-11-08"),
        )

    @Test
    fun `a weekend day uses the last rate published before it`() {
        val lookup = found(series.rateInForce(CurrencyCode.EUR, d("2026-11-08")))

        lookup.rate.date shouldBe d("2026-11-06")
        lookup.rate.rate shouldBe bd("390.12")
        lookup.neededFor shouldBe d("2026-11-08")
    }

    @Test
    fun `a gap longer than seven days blocks instead of using a stale rate`() {
        val lookup = series.rateInForce(CurrencyCode.EUR, d("2026-11-17"))

        lookup.shouldBeInstanceOf<RateLookup.Missing>().issue.code shouldBe "FX_RATE_MISSING"
        lookup.issue.blocking shouldBe true
        lookup.issue.hu() shouldContain "Nincs MNB EUR-árfolyam 2026-11-17 napra"
        found(series.rateInForce(CurrencyCode.EUR, d("2026-11-16"))).rate.date shouldBe d("2026-11-09")
    }

    @Test
    fun `a rate quoted per 100 units converts per unit, and forints need no rate`() {
        found(series.rateInForce(CurrencyCode.JPY, d("2026-11-06"))).rate.toHuf(money("1000", "JPY")) shouldBe huf("2513.0")
        found(series.rateInForce(CurrencyCode.HUF, d("2026-11-08"))).rate.toHuf(huf(500)) shouldBe huf(500)
    }

    @Test
    fun `the VAT conversion day is the tax point, the payment day of an advance, or the issue day of a periodic invoice`() {
        val normal = euSale.items.single()
        FxRules.vatRateDate(euSale, normal).basis shouldBe VatRateDateBasis.TAX_POINT
        FxRules.vatRateDate(euSale, normal).date shouldBe d("2026-11-08")
        FxRules.vatRateDate(euSale, normal.copy(advance = true)).basis shouldBe VatRateDateBasis.ADVANCE_PAYMENT
        FxRules.vatRateDate(euSale.copy(periodicSettlement = true), normal).date shouldBe d("2026-11-10")
    }

    @Test
    fun `VAT is converted with the MNB rate on the tax point under the MNB election`() {
        val lookup = found(FxConverter(series, VatFxElection.MNB).vatRate(euSale, euSale.items.single()))

        lookup.rate.toHuf(money("1000.00", "EUR")) shouldBe huf(390_120)
        lookup.basis.hu() shouldContain "MNB-árfolyam (80. § (2) b), bejelentett választás)"
    }

    @Test
    fun `without an MNB election the VAT conversion blocks, because the required rate is not available`() {
        val lookup = FxConverter(series, VatFxElection.BANK_SELLING_RATE).vatRate(euSale, euSale.items.single())

        lookup.shouldBeInstanceOf<RateLookup.Missing>().issue.code shouldBe "FX_SOURCE_UNSUPPORTED"
        lookup.issue.hu()
    }

    @Test
    fun `the forint amounts printed on a domestic invoice are used, and a different own conversion is reported`() {
        val eurPurchase =
            invoice(
                "SH-EUR",
                InvoiceDirection.INBOUND,
                "Example Shop Kft.",
                "HU",
                listOf(item("100.00", "27.00", "0.27").copy(netAmountHuf = huf("39500"), vatAmountHuf = huf("10665"))),
                currency = "EUR",
            ).copy(
                taxPointDate = LocalDate.parse("2026-11-06"),
            )
        val classified = InvoiceClassifier(OWN, RuleBook.DEFAULT).classify(eurPurchase, SupplierMemory.EMPTY)

        val build = VatLines.convert(classified, FxConverter(series, VatFxElection.MNB), SupplierMemory.EMPTY, RuleBook.DEFAULT)

        build.lines.single().netHuf shouldBe huf(39_500)
        build.lines.single().vatHuf shouldBe huf(10_665)
        build.issues.single().code shouldBe "INVOICE_FX_DIFFERS"
        build.issues.single().blocking shouldBe false
        build.issues.single().hu() shouldContain "ellenőrizd az árfolyam forrását"
        build.lines
            .single()
            .note
            ?.hu()
            .orEmpty() shouldContain ":"
    }
}
