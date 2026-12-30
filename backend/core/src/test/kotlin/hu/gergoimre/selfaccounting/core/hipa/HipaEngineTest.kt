package hu.gergoimre.selfaccounting.core.hipa

import hu.gergoimre.selfaccounting.core.Fixtures.BUDAPEST
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.profile.Municipality
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class HipaEngineTest {
    private val engine = HipaEngine(RuleBook.DEFAULT)

    private fun input(
        year: Int,
        revenue: Long,
        advancePaid: Long = 0,
        refund: Boolean = false,
        method: HipaMethod = HipaMethod.BANDED,
    ) = HipaInput(year, huf(revenue), method, huf(advancePaid), refund)

    @Test
    fun `golden - June 1 2026 start in Budapest gives 214 of 365 days of the 2 500 000 base at 2 percent, 29 315 Ft`() {
        val result = engine.compute(profile(start = d("2026-06-01")), input(2026, 5_000_000))

        result.liableDays shouldBe 214
        result.band!!.base shouldBeEqualComparingTo huf(2_500_000)
        // 2 500 000 × 214 / 365 = 1 465 753.42 → 1 465 753; × 2% = 29 315.06 → 29 315.
        result.base shouldBeEqualComparingTo huf(1_465_753)
        result.tax shouldBeEqualComparingTo huf(29_315)
        result.nextYearAdvance!! shouldBeEqualComparingTo huf(29_315)
        result.payable shouldBeEqualComparingTo huf(29_315)
        result.returnReasons shouldContainExactly listOf(HipaReturnReason.FIRST_YEAR_METHOD_CHOICE, HipaReturnReason.TAX_EXCEEDS_ADVANCE)
        result.issues shouldBe emptyList()
    }

    @Test
    fun `the band is picked by revenue annualised over the liable days - 15M in 214 days is over the 25M limit`() {
        val result = engine.compute(profile(start = d("2026-06-01")), input(2026, 15_000_000))

        result.annualisedRevenue shouldBeEqualComparingTo huf("25584112.15")
        result.band shouldBe null
        result.generalMethodForcedNextYear shouldBe true
        result.nextYearAdvance shouldBe null
        result.issues.single().code shouldBe "HIPA_BANDED_LIMIT_EXCEEDED"
        result.issues.single().hu() shouldContain "az általános módszer kötelező"
        result.isBlocked shouldBe true
    }

    @Test
    fun `band limits are inclusive - 12 000 000 stays in the first band, one forint more moves up`() {
        val full = profile(start = d("2026-01-01"))

        engine.compute(full, input(2026, 12_000_000)).tax shouldBeEqualComparingTo huf(50_000)
        engine.compute(full, input(2026, 12_000_001)).tax shouldBeEqualComparingTo huf(120_000)
        engine.compute(full, input(2026, 25_000_000)).tax shouldBeEqualComparingTo huf(170_000)
    }

    @Test
    fun `second year - the tax above the advance is payable and needs a return`() {
        val result = engine.compute(profile(start = d("2026-06-01")), input(2027, 10_000_000, advancePaid = 29_315))

        result.tax shouldBeEqualComparingTo huf(50_000)
        result.payable shouldBeEqualComparingTo huf(20_685)
        result.returnReasons shouldContainExactly listOf(HipaReturnReason.TAX_EXCEEDS_ADVANCE)
        result.nextYearAdvance!! shouldBeEqualComparingTo huf(50_000)
    }

    @Test
    fun `an advance covering the tax needs no return unless a refund is asked`() {
        val owner = profile(start = d("2026-01-01"))

        val settled = engine.compute(owner, input(2027, 5_000_000, advancePaid = 60_000))
        settled.returnRequired shouldBe false
        settled.payable shouldBeEqualComparingTo Forint.ZERO
        settled.refund shouldBeEqualComparingTo Forint.ZERO

        val refund = engine.compute(owner, input(2027, 5_000_000, advancePaid = 60_000, refund = true))
        refund.returnReasons shouldContainExactly listOf(HipaReturnReason.REFUND_REQUESTED)
        refund.refund shouldBeEqualComparingTo huf(10_000)
    }

    @Test
    fun `a move splits the base by the days at each municipality and asks for review`() {
        val pecs = Municipality("Pécs", "19415", bd("0.02"))
        val moved =
            profile(start = d("2026-01-01")).copy(
                localBusinessTax =
                    listOf(
                        Period(DateRange(d("2026-01-01"), d("2027-06-30")), BUDAPEST),
                        Period(DateRange(d("2027-07-01"), null), pecs),
                    ),
            )

        val result = engine.compute(moved, input(2027, 5_000_000))

        result.shares.map { it.municipality.name to it.liableDays } shouldContainExactly listOf("Budapest" to 181, "Pécs" to 184)
        // 2 500 000 × 181/365 = 1 239 726.03 → 1 239 726 → 24 795; × 184/365 = 1 260 273.97 → 1 260 274 → 25 205.
        result.shares.map { it.tax } shouldContainExactly listOf(huf(24_795), huf(25_205))
        result.tax shouldBeEqualComparingTo huf(50_000)
        result.issues.single().let {
            it.code shouldBe "HIPA_MUNICIPALITY_SPLIT"
            it.blocking shouldBe false
        }
    }

    @Test
    fun `the general method is not computed - blocking`() {
        val result = engine.compute(profile(), input(2026, 5_000_000, method = HipaMethod.GENERAL))

        result.issues.single().code shouldBe "HIPA_GENERAL_METHOD_UNSUPPORTED"
        result.tax shouldBeEqualComparingTo Forint.ZERO
        result.isBlocked shouldBe true
    }
}
