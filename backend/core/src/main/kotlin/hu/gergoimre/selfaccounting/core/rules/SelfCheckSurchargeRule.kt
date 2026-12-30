package hu.gergoimre.selfaccounting.core.rules

import hu.gergoimre.platform.core.money.Money
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** The central bank base rate (jegybanki alapkamat) from [from] until the next segment starts. */
data class BaseRateSegment(
    val from: LocalDate,
    /** As a fraction: 0.0575 for 5.75%. */
    val rate: BigDecimal,
)

/** The base rate by date, known up to and including [knownUntil]; a day outside is never guessed. */
data class BaseRates(
    val segments: List<BaseRateSegment>,
    val knownUntil: LocalDate,
) {
    /** The rate in force on [day], or null when no segment covers it. */
    fun on(day: LocalDate): BigDecimal? =
        if (day.isAfter(knownUntil)) null else segments.filter { !it.from.isAfter(day) }.maxByOrNull { it.from }?.rate
}

/**
 * The surcharge's daily rate: (base rate × [multiplier] + [addition]) / [yearDays], in percent cut
 * to [percentDecimals] decimals, the further decimals dropped.
 */
data class DailyRateRule(
    val multiplier: BigDecimal,
    val addition: BigDecimal,
    val yearDays: Int,
    val percentDecimals: Int,
)

/** Which days accrue: from the due date or the day after it, through the self-check's day or the day before it. */
data class DayCountRule(
    val startsDayAfterDue: Boolean,
    val includesSelfCheckDay: Boolean,
)

/** How the total is rounded ([step], e.g. 1 or 1,000 Ft) and its cap, if any. */
data class SurchargeLimits(
    val step: Money,
    val rounding: RoundingMode,
    val cap: Money?,
)

/** When no surcharge is due; a rule lists the ones the law grants. */
enum class SurchargeExemption {
    /** The self-check only changes a refund claim. */
    REFUND_CLAIM,

    /** Filed before the original return's due date. */
    BEFORE_DUE_DATE,

    /**
     * A self-check of a return filed in eÁFA within 15 days of that filing, counted from the due date
     * instead when the return was filed after it; the filing day itself does not count.
     */
    EAFA_WITHIN_15_DAYS,
}

/**
 * The self-check surcharge (önellenőrzési pótlék, Art. 211–212. §), every part a separately sourced
 * value: base rates by date, the daily-rate formula, which days count, the repeat multiplier, rounding
 * and cap, and the exemptions. [RuleBook.DEFAULT] holds none until the statute text is confirmed.
 */
data class SelfCheckSurchargeRule(
    val baseRates: Sourced<BaseRates>,
    val dailyRate: Sourced<DailyRateRule>,
    val dayCount: Sourced<DayCountRule>,
    /** Applied to a repeated self-check of the same return. */
    val repeatMultiplier: Sourced<BigDecimal>,
    val limits: Sourced<SurchargeLimits>,
    val exemptions: Sourced<Set<SurchargeExemption>>,
) {
    val isProvisional: Boolean
        get() = listOf(baseRates, dailyRate, dayCount, repeatMultiplier, limits, exemptions).any { it.isProvisional }

    companion object {
        /** Named by the blocking issue while the rule is unset. */
        const val LAW = "Art. 211–212. § (önellenőrzési pótlék)"
    }
}
