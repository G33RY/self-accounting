package hu.gergoimre.selfaccounting.core.revision

import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.rules.BaseRateSegment
import hu.gergoimre.selfaccounting.core.rules.BaseRates
import hu.gergoimre.selfaccounting.core.rules.DailyRateRule
import hu.gergoimre.selfaccounting.core.rules.DayCountRule
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.SelfCheckSurchargeRule
import hu.gergoimre.selfaccounting.core.rules.Sourced
import hu.gergoimre.selfaccounting.core.rules.SurchargeExemption
import hu.gergoimre.selfaccounting.core.rules.SurchargeLimits
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * The self-check surcharge calculator with INVENTED rule values: none of the numbers below is the law.
 * The statute (Art. 211–212. §) has not been read; the rule stays unset in [RuleBook.DEFAULT] until it is.
 *
 * For orientation only, a secondary source's worked example (BDO): 4,000,000 Ft × 1 day × 0.015% (base
 * rate 5.75%) + 4,000,000 Ft × 51 days × 0.015% (base rate 5.50%) = 31,200 Ft. It is not used as an
 * expected legal value: it applies one flat daily rate to two different base rates, which another
 * secondary source (Pénzcentrum) words differently, with a 5,000 Ft cap and rounding to 1,000 Ft.
 */
class SelfCheckSurchargeTest {
    private val source = "invented for the test"

    /** 3.65% then 7.30%: with a 365-day year, exactly 0.01% then 0.02% a day. */
    private fun rule(
        repeatMultiplier: BigDecimal = BigDecimal("1.5"),
        roundingStep: Long = 1,
        cap: Long? = null,
        exemptions: Set<SurchargeExemption> = emptySet(),
    ) = SelfCheckSurchargeRule(
        baseRates =
            Sourced.provisional(
                BaseRates(
                    listOf(
                        BaseRateSegment(LocalDate.of(2030, 1, 1), BigDecimal("0.0365")),
                        BaseRateSegment(LocalDate.of(2030, 2, 1), BigDecimal("0.0730")),
                    ),
                    knownUntil = LocalDate.of(2030, 3, 31),
                ),
                source,
            ),
        dailyRate = Sourced.provisional(DailyRateRule(multiplier = BigDecimal.ONE, addition = BigDecimal.ZERO, yearDays = 365), source),
        dayCount = Sourced.provisional(DayCountRule(startsDayAfterDue = true, includesSelfCheckDay = true), source),
        repeatMultiplier = Sourced.provisional(repeatMultiplier, source),
        limits = Sourced.provisional(SurchargeLimits(Forint.of(roundingStep), RoundingMode.HALF_UP, cap?.let(Forint::of)), source),
        exemptions = Sourced.provisional(exemptions, source),
    )

    private val due = LocalDate.of(2030, 1, 29)

    private fun input(
        selfCheckDate: LocalDate = LocalDate.of(2030, 2, 3),
        repeated: Boolean = false,
        refund: Boolean = false,
        originalSubmitted: LocalDate? = null,
    ) = SelfCheckSurcharge.Input(Forint.of(1_000_000), due, selfCheckDate, repeated, refund, originalSubmitted)

    @Test
    fun `each day is charged at the base rate in force on it, from the day after the due date`() {
        val result = SelfCheckSurcharge.compute(rule(), input())

        // 30-31 January: 2 days × 1,000,000 × 0.01% = 200; 1-3 February: 3 days × 0.02% = 600.
        result.shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>().amount shouldBe Forint.of(800)
        result.segments.map { it.days to it.amount } shouldBe listOf(2 to Forint.of(200), 3 to Forint.of(600))
    }

    @Test
    fun `a repeated self-check multiplies the surcharge by the rule's repeat multiplier`() {
        SelfCheckSurcharge
            .compute(rule(), input(repeated = true))
            .shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()
            .amount shouldBe Forint.of(1_200)
    }

    @Test
    fun `the rule's rounding step and cap apply last`() {
        SelfCheckSurcharge.compute(rule(roundingStep = 1_000), input()).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>().amount shouldBe
            Forint.of(1_000)
        SelfCheckSurcharge.compute(rule(cap = 500), input()).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>().amount shouldBe
            Forint.of(500)
    }

    @Test
    fun `a day without a known base rate is never guessed`() {
        val before = SelfCheckSurcharge.compute(rule(), input().copy(dueDate = LocalDate.of(2029, 12, 30)))
        val after = SelfCheckSurcharge.compute(rule(), input(selfCheckDate = LocalDate.of(2030, 4, 2)))

        before.shouldBeInstanceOf<SelfCheckSurcharge.Result.RateUnknown>().day shouldBe LocalDate.of(2029, 12, 31)
        after.shouldBeInstanceOf<SelfCheckSurcharge.Result.RateUnknown>().day shouldBe LocalDate.of(2030, 4, 1)
    }

    @Test
    fun `an exemption counts only when the rule lists it`() {
        val early = input(selfCheckDate = LocalDate.of(2030, 1, 20))
        val refund = input(refund = true)
        val eafa = input(selfCheckDate = LocalDate.of(2030, 1, 25), originalSubmitted = LocalDate.of(2030, 1, 15))
        val all = rule(exemptions = SurchargeExemption.entries.toSet())

        SelfCheckSurcharge.compute(all, early) shouldBe SelfCheckSurcharge.Result.Exempt(SurchargeExemption.BEFORE_DUE_DATE)
        SelfCheckSurcharge.compute(all, refund) shouldBe SelfCheckSurcharge.Result.Exempt(SurchargeExemption.REFUND_CLAIM)
        SelfCheckSurcharge.compute(rule(exemptions = setOf(SurchargeExemption.EAFA_WITHIN_15_DAYS)), eafa) shouldBe
            SelfCheckSurcharge.Result.Exempt(SurchargeExemption.EAFA_WITHIN_15_DAYS)
        SelfCheckSurcharge.compute(rule(), refund).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()
    }

    @Test
    fun `the eÁFA exemption needs both the 15 days and the due date`() {
        val rule = rule(exemptions = setOf(SurchargeExemption.EAFA_WITHIN_15_DAYS))
        val late = input(selfCheckDate = LocalDate.of(2030, 1, 31), originalSubmitted = LocalDate.of(2030, 1, 20))
        val slow = input(selfCheckDate = LocalDate.of(2030, 1, 28), originalSubmitted = LocalDate.of(2030, 1, 10))

        SelfCheckSurcharge.compute(rule, late).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()
        // Before the due date nothing accrues anyway: no day is charged.
        SelfCheckSurcharge.compute(rule, slow).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>().amount shouldBe Forint.ZERO
    }

    @Test
    fun `the built-in rule book leaves the surcharge rule unset until the statute is read`() {
        RuleBook.DEFAULT.selfCheckSurcharge.shouldBeNull()
    }
}
