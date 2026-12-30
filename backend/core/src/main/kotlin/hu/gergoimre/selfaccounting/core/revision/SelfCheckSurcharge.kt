package hu.gergoimre.selfaccounting.core.revision

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.rules.SelfCheckSurchargeRule
import hu.gergoimre.selfaccounting.core.rules.SurchargeExemption
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Computes a self-check surcharge from a [SelfCheckSurchargeRule]: each accruing day is charged at
 * the daily rate of the base rate in force on it, cut to the rule's decimals, the total is multiplied for a repeated self-check,
 * then rounded and capped. It applies only what the rule says; it holds no legal value of its own.
 */
object SelfCheckSurcharge {
    data class Input(
        /** The growth of the payable tax, in forints. */
        val increase: Money,
        val dueDate: LocalDate,
        val selfCheckDate: LocalDate,
        val repeated: Boolean,
        /** The self-check changes only a refund claim. */
        val refundClaim: Boolean,
        /** When the original return was filed in eÁFA, if it was. */
        val originalSubmittedInEafa: LocalDate?,
    )

    /** Days at one base rate. */
    data class Segment(
        val from: LocalDate,
        val to: LocalDate,
        val days: Int,
        val baseRate: BigDecimal,
        val amount: Money,
    )

    sealed interface Result {
        data class Due(
            val amount: Money,
            val segments: List<Segment>,
        ) : Result

        data class Exempt(
            val exemption: SurchargeExemption,
        ) : Result

        /** No base rate is known for [day]: the surcharge cannot be computed. */
        data class RateUnknown(
            val day: LocalDate,
        ) : Result
    }

    fun compute(
        rule: SelfCheckSurchargeRule,
        input: Input,
    ): Result {
        exemption(rule, input)?.let { return Result.Exempt(it) }
        if (!input.increase.isPositive) return Result.Due(Forint.ZERO, emptyList())
        val count = rule.dayCount.value
        val first = if (count.startsDayAfterDue) input.dueDate.plusDays(1) else input.dueDate
        val last = if (count.includesSelfCheckDay) input.selfCheckDate else input.selfCheckDate.minusDays(1)
        val days = if (last.isBefore(first)) emptyList() else (0..ChronoUnit.DAYS.between(first, last)).map { first.plusDays(it) }
        val rates = rule.baseRates.value
        val byDay = days.map { day -> day to (rates.on(day) ?: return Result.RateUnknown(day)) }
        val daily = rule.dailyRate.value
        val segments =
            byDay
                .fold(mutableListOf<MutableList<Pair<LocalDate, BigDecimal>>>()) { runs, entry ->
                    if (runs
                            .lastOrNull()
                            ?.last()
                            ?.second
                            ?.compareTo(entry.second) ==
                        0
                    ) {
                        runs.last() += entry
                    } else {
                        runs += mutableListOf(entry)
                    }
                    runs
                }.map { run ->
                    val rate = run.first().second
                    val perDayPercent =
                        (rate * daily.multiplier + daily.addition)
                            .movePointRight(2)
                            .divide(BigDecimal(daily.yearDays), daily.percentDecimals, RoundingMode.DOWN)
                    val perDay = perDayPercent.movePointLeft(2)
                    Segment(run.first().first, run.last().first, run.size, rate, input.increase * (perDay * BigDecimal(run.size)))
                }
        val raw = segments.map { it.amount }.sum(Forint.HUF)
        val multiplied = if (input.repeated) raw * rule.repeatMultiplier.value else raw
        val limits = rule.limits.value
        val rounded = multiplied.roundedToStep(limits.step.amount, limits.rounding)
        val capped = limits.cap?.takeIf { rounded > it } ?: rounded
        return Result.Due(capped, segments)
    }

    private fun exemption(
        rule: SelfCheckSurchargeRule,
        input: Input,
    ): SurchargeExemption? {
        val granted = rule.exemptions.value
        val submitted = input.originalSubmittedInEafa
        return when {
            SurchargeExemption.REFUND_CLAIM in granted && input.refundClaim -> {
                SurchargeExemption.REFUND_CLAIM
            }

            SurchargeExemption.BEFORE_DUE_DATE in granted && !input.selfCheckDate.isAfter(input.dueDate) -> {
                SurchargeExemption.BEFORE_DUE_DATE
            }

            SurchargeExemption.EAFA_WITHIN_15_DAYS in granted &&
                submitted != null &&
                !input.selfCheckDate.isAfter(minOf(submitted, input.dueDate).plusDays(EAFA_DAYS)) -> {
                SurchargeExemption.EAFA_WITHIN_15_DAYS
            }

            else -> {
                null
            }
        }
    }

    /**
     * Art. 211. § (3) c): "a bevallás benyújtásától, de legkésőbb az esedékességétől számított tizenöt
     * napon belül"; the day the count starts on is not one of the 15 (Air. 52. § (1)).
     */
    private const val EAFA_DAYS = 15L
}
