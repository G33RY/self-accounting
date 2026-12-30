package hu.gergoimre.selfaccounting.core.vat

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** When the owner leaves the VAT scheme, the return of the last period under it asks for the row 35 adjustment. */
class CapitalAssetAdjustmentTest {
    private val december2026 = DateRange(d("2026-12-01"), d("2026-12-31"))
    private val january2027 = DateRange(d("2027-01-01"), d("2027-01-31"))

    private fun statuses(vararg periods: Pair<String, VatStatus>) =
        periods.mapIndexed { i, (start, status) ->
            val end = periods.getOrNull(i + 1)?.first?.let { d(it).minusDays(1) }
            Period(DateRange(d(start), end), status)
        }

    @Test
    fun `switching to the small business exemption on 1 January puts the question on December's return`() {
        val owner =
            profile(
                start = d("2025-03-01"),
                vatStatus = statuses("2025-03-01" to VatStatus.STANDARD, "2027-01-01" to VatStatus.SMALL_BUSINESS_EXEMPT),
            )

        VatSchemeExits.closingIn(owner, december2026) shouldBe listOf(d("2027-01-01"))
        VatSchemeExits.closingIn(owner, january2027) shouldBe emptyList()
        VatSchemeExits.closingIn(owner, DateRange(d("2026-11-01"), d("2026-11-30"))) shouldBe emptyList()
    }

    @Test
    fun `a quarterly return covering the last day under the scheme carries the question`() {
        val owner =
            profile(
                start = d("2025-03-01"),
                vatStatus = statuses("2025-03-01" to VatStatus.STANDARD, "2027-01-01" to VatStatus.SMALL_BUSINESS_EXEMPT),
            )

        VatSchemeExits.closingIn(owner, DateRange(d("2026-10-01"), d("2026-12-31"))) shouldBe listOf(d("2027-01-01"))
    }

    @Test
    fun `staying in the scheme, entering it, or closing the business is no exit from the VAT scheme`() {
        VatSchemeExits.closingIn(profile(start = d("2025-03-01")), december2026) shouldBe emptyList()
        val entering =
            profile(
                start = d("2025-03-01"),
                vatStatus = statuses("2025-03-01" to VatStatus.SMALL_BUSINESS_EXEMPT, "2027-01-01" to VatStatus.STANDARD),
            )
        VatSchemeExits.closingIn(entering, december2026) shouldBe emptyList()
        VatSchemeExits.closingIn(profile(start = d("2025-03-01"), end = d("2026-12-31")), december2026) shouldBe emptyList()
    }

    @Test
    fun `each exit is asked about on its own`() {
        val owner =
            profile(
                start = d("2024-01-01"),
                vatStatus =
                    statuses(
                        "2024-01-01" to VatStatus.STANDARD,
                        "2025-01-01" to VatStatus.SMALL_BUSINESS_EXEMPT,
                        "2026-01-01" to VatStatus.STANDARD,
                        "2027-01-01" to VatStatus.SMALL_BUSINESS_EXEMPT,
                    ),
            )

        VatSchemeExits.of(owner) shouldBe listOf(d("2025-01-01"), d("2027-01-01"))
    }

    @Test
    fun `the input VAT a purchase deducts is its VAT times the deductible share, computed for reverse-charged lines`() {
        fun line(
            treatment: VatTreatment,
            vat: Long = 0,
            share: String = "1",
            kind: VatLineKind = VatLineKind.SUPPLY,
        ) = VatLine("l", d("2026-11-10"), treatment, huf(100_000), bd("0.27"), huf(vat), deductibleShare = bd(share), kind = kind)

        line(VatTreatment.DOMESTIC_PURCHASE, 27_000, "0.5").deductibleTax() shouldBe huf(13_500)
        line(VatTreatment.EU_SERVICE_PURCHASE).deductibleTax() shouldBe huf(27_000)
        line(VatTreatment.NON_EU_SERVICE_PURCHASE).deductibleTax() shouldBe huf(27_000)
        line(VatTreatment.EU_GOODS_PURCHASE, share = "0.7").deductibleTax() shouldBe huf(18_900)
        line(VatTreatment.IMPORT_VAT, 27_000).deductibleTax() shouldBe huf(27_000)
        line(VatTreatment.DOMESTIC_SALE, 27_000).deductibleTax() shouldBe null
        line(VatTreatment.NO_VAT_PURCHASE).deductibleTax() shouldBe null
        line(VatTreatment.DOMESTIC_PURCHASE, 27_000, kind = VatLineKind.DEDUCTION_REVERSAL).deductibleTax() shouldBe null
    }
}
