package hu.gergoimre.selfaccounting.core.revision

import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.rules.BaseRateSegment
import hu.gergoimre.selfaccounting.core.rules.BaseRates
import hu.gergoimre.selfaccounting.core.rules.Certainty
import hu.gergoimre.selfaccounting.core.rules.DailyRateRule
import hu.gergoimre.selfaccounting.core.rules.DayCountRule
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.SelfCheckSurchargeRule
import hu.gergoimre.selfaccounting.core.rules.Sourced
import hu.gergoimre.selfaccounting.core.rules.SurchargeExemption
import hu.gergoimre.selfaccounting.core.rules.SurchargeLimits
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * The self-check surcharge calculator with INVENTED rule values, apart from the worked example built from
 * the statute's steps, and the tests of the rule [RuleBook.DEFAULT] holds (confirmed by the owner, 2026-12-30).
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

    private val builtIn get() = RuleBook.DEFAULT.selfCheckSurcharge.shouldNotBeNull()

    private fun builtInInput(
        amount: Long = 10_000_000,
        selfCheckDate: LocalDate = LocalDate.of(2026, 9, 19),
        repeated: Boolean = false,
        originalSubmitted: LocalDate? = null,
    ) = SelfCheckSurcharge.Input(Forint.of(amount), LocalDate.of(2026, 8, 20), selfCheckDate, repeated, false, originalSubmitted)

    /** The worked example above, now with the rule the app files with: 30 days × 10,000,000 Ft × 0.015%. */
    @Test
    fun `the built-in rule book charges the statute's surcharge`() {
        SelfCheckSurcharge.compute(builtIn, builtInInput()).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>().amount shouldBe
            Forint.of(45_000)
    }

    /**
     * Art. 212. § (1a): a repeated self-check of the same return costs one and a half times as much,
     * before rounding: 45,000 Ft × 1.5 = 67,500 Ft, rounded to a thousand with 500 up = 68,000 Ft.
     */
    @Test
    fun `the built-in rule book charges a repeated self-check one and a half times`() {
        SelfCheckSurcharge
            .compute(
                builtIn,
                builtInInput(repeated = true),
            ).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()
            .amount shouldBe
            Forint.of(68_000)
    }

    /**
     * Rounded to 1,000 Ft, 499 Ft down and 500 Ft up (NAV 2665 kitöltési útmutató; Art. 2. melléklet I. A) 1.):
     * 3,700,000 Ft × 30 days × 0.015% = 16,650 Ft → 17,000 Ft; 3,300,000 Ft → 14,850 Ft → 15,000 Ft;
     * 3,200,000 Ft → 14,400 Ft → 14,000 Ft; 1,000,000 Ft → 4,500 Ft → 5,000 Ft.
     */
    @Test
    fun `the built-in rule book rounds the surcharge to a thousand forints, five hundred up`() {
        listOf(3_700_000L to 17_000L, 3_300_000L to 15_000L, 3_200_000L to 14_000L, 1_000_000L to 5_000L).forEach { (amount, expected) ->
            SelfCheckSurcharge
                .compute(
                    builtIn,
                    builtInInput(amount = amount),
                ).shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>()
                .amount shouldBe
                Forint.of(expected)
        }
    }

    /** Art. 211. § (3) c): an eÁFA return self-checked within 15 days of its filing owes no surcharge. */
    @Test
    fun `the built-in rule book owes nothing for an eAFA self-check within fifteen days of the filing`() {
        SelfCheckSurcharge
            .compute(builtIn, builtInInput(selfCheckDate = LocalDate.of(2026, 8, 24), originalSubmitted = LocalDate.of(2026, 8, 10)))
            .shouldBeInstanceOf<SelfCheckSurcharge.Result.Exempt>()
    }

    /** The base rate after the last day the rule book knows is never guessed: the self-check waits for it. */
    @Test
    fun `the built-in rule book does not guess the base rate after the last day it knows`() {
        val pastKnown =
            builtIn.baseRates.value.knownUntil
                .plusDays(1)
        SelfCheckSurcharge
            .compute(
                builtIn,
                builtInInput(selfCheckDate = pastKnown),
            ).shouldBeInstanceOf<SelfCheckSurcharge.Result.RateUnknown>()
    }

    /** Which days count comes from NAV's form guide and calculator, not the statute, so the rule is provisional. */
    @Test
    fun `the built-in rule's day count is provisional and the statute's figures are confirmed`() {
        builtIn.dayCount.certainty shouldBe Certainty.PROVISIONAL
        listOf(builtIn.baseRates, builtIn.dailyRate, builtIn.repeatMultiplier, builtIn.limits, builtIn.exemptions).forEach {
            it.certainty shouldBe Certainty.CONFIRMED
        }
        builtIn.isProvisional shouldBe true
    }
}
