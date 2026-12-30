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
 * The self-check surcharge calculator with INVENTED rule values, apart from the worked example built from
 * the statute's steps. The rule stays unset in [RuleBook.DEFAULT] until the owner confirms its values.
 *
 * A secondary source's example (BDO): 4,000,000 Ft × 1 day × 0.015% (base rate 5.75%) + 4,000,000 Ft ×
 * 51 days × 0.015% (base rate 5.50%) = 31,200 Ft. One daily rate for both base rates is what the
 * statute gives: both are 0.015% once cut to three decimals (Art. 212. § (1b) → 209. § (2)).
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
        dailyRate =
            Sourced.provisional(
                DailyRateRule(multiplier = BigDecimal.ONE, addition = BigDecimal.ZERO, yearDays = 365, percentDecimals = 3),
                source,
            ),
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

    /**
     * Art. 211. § (3) c): "az önellenőrzést a bevallás benyújtásától, de legkésőbb az esedékességétől
     * számított tizenöt napon belül nyújtja be": 15 days from the filing, or from the due date when the
     * return was filed after it; nothing ends the window at the due date. The day the count starts on
     * does not count (Air. 52. § (1)). Due date 29 January.
     */
    @Test
    fun `the eÁFA exemption runs 15 days from the filing, or from the due date for a late return`() {
        val rule = rule(exemptions = setOf(SurchargeExemption.EAFA_WITHIN_15_DAYS))

        fun check(
            filed: LocalDate,
            selfCheck: LocalDate,
        ) = SelfCheckSurcharge.compute(rule, input(selfCheckDate = selfCheck, originalSubmitted = filed))
        val exempt = SelfCheckSurcharge.Result.Exempt(SurchargeExemption.EAFA_WITHIN_15_DAYS)

        // Filed 20 January: the 15 days end on 4 February, after the due date.
        check(LocalDate.of(2030, 1, 20), LocalDate.of(2030, 1, 31)) shouldBe exempt
        check(LocalDate.of(2030, 1, 20), LocalDate.of(2030, 2, 4)) shouldBe exempt
        check(LocalDate.of(2030, 1, 20), LocalDate.of(2030, 2, 5)).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()
        // Filed late, on 10 February: the 15 days run from the due date and end on 13 February.
        check(LocalDate.of(2030, 2, 10), LocalDate.of(2030, 2, 13)) shouldBe exempt
        check(LocalDate.of(2030, 2, 10), LocalDate.of(2030, 2, 14)).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()
        // Filed 10 January, self-checked on 28 January: outside the 15 days, but before the due date no day is charged.
        check(LocalDate.of(2030, 1, 10), LocalDate.of(2030, 1, 28)).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>().amount shouldBe
            Forint.ZERO
    }

    /**
     * A worked example from the statute's own steps (NAV gives none): Art. 212. § (1) base rate ÷ 365 a
     * day, its daily rate in percent cut to three decimals (212. § (1b) → 209. § (2)), the days from the
     * day after the deadline to the filing day (NAV 2678 kitöltési útmutató, 2026-12-08). MNB base rate
     * 5.75% from 2026-07-22, 5.50% from 2026-08-26: both a day are 0.015% (5.75 ÷ 365 = 0.01575…,
     * 5.50 ÷ 365 = 0.01506…). Due 2026-08-20, filed 2026-09-19: 30 days × 10,000,000 Ft × 0.015% =
     * 45,000 Ft (uncut it would be 45,548 Ft).
     */
    @Test
    fun `the daily rate in percent is cut to three decimals before the days are charged`() {
        val rule =
            rule().copy(
                baseRates =
                    Sourced.provisional(
                        BaseRates(
                            listOf(
                                BaseRateSegment(LocalDate.of(2026, 7, 22), BigDecimal("0.0575")),
                                BaseRateSegment(LocalDate.of(2026, 8, 26), BigDecimal("0.0550")),
                            ),
                            knownUntil = LocalDate.of(2026, 12, 31),
                        ),
                        source,
                    ),
            )
        val input =
            SelfCheckSurcharge.Input(
                Forint.of(10_000_000),
                LocalDate.of(2026, 8, 20),
                LocalDate.of(2026, 9, 19),
                false,
                false,
                null,
            )

        val result = SelfCheckSurcharge.compute(rule, input).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()

        result.segments.map { it.days to it.amount } shouldBe listOf(5 to Forint.of(7_500), 25 to Forint.of(37_500))
        result.amount shouldBe Forint.of(45_000)
    }

    @Test
    fun `the built-in rule book leaves the surcharge rule unset until the statute is read`() {
        RuleBook.DEFAULT.selfCheckSurcharge.shouldBeNull()
    }
}
