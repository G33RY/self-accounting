package hu.gergoimre.selfaccounting.core.fx

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.ExchangeRate
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.Forint
import java.math.BigDecimal
import java.time.LocalDate

/** One published exchange rate: [rate] forints for [unit] units of [currency] (MNB quotes e.g. JPY per 100). */
data class FxRate(
    val currency: CurrencyCode,
    val date: LocalDate,
    val rate: BigDecimal,
    val unit: Int = 1,
) {
    init {
        require(unit > 0) { "Unit must be positive, was $unit" }
        require(rate.signum() > 0) { "Rate must be positive, was $rate" }
    }

    /**
     * Forints per one unit. MNB's unit is 1 or 100, so the division is exact: the value keeps the
     * published digits, and a unit that would not divide exactly fails instead of rounding.
     */
    val perUnit: BigDecimal get() = rate.divide(BigDecimal(unit))

    fun toExchangeRate(): ExchangeRate = ExchangeRate(currency, Forint.HUF, perUnit)

    /** [amount] in forints at this rate, unrounded. */
    fun toHuf(amount: Money): Money = amount.convert(toExchangeRate())
}

/** The outcome of a rate lookup: the rate applied, or a blocking issue saying why there is none. */
sealed interface RateLookup {
    data class Found(
        val rate: FxRate,
        /** The day the rate was needed for; [rate] may be from an earlier publication day. */
        val neededFor: LocalDate,
        /** The rule that chose the day, with its legal source. */
        val basis: Text,
    ) : RateLookup

    data class Missing(
        val issue: Issue,
    ) : RateLookup
}

/**
 * MNB official rates, as fetched daily by the app. MNB publishes on Hungarian working days only, so the
 * rate in force on a weekend or holiday is the last one published before it ("az utolsó … közzétett",
 * Áfa tv. 80. § (2) b)). The lookup goes back at most [MAX_DAYS_BACK] days; a longer gap means the
 * stored series is incomplete, which blocks rather than silently using a stale rate.
 */
class MnbRateSeries(
    rates: Iterable<FxRate>,
) {
    private val byCurrency: Map<CurrencyCode, Map<LocalDate, FxRate>>

    init {
        val grouped = rates.groupBy { it.currency }
        byCurrency =
            grouped.mapValues { (currency, list) ->
                list.groupBy { it.date }.mapValues { (date, sameDay) ->
                    require(
                        sameDay.map { it.perUnit }.distinctBy { it.stripTrailingZeros() }.size == 1,
                    ) { "Conflicting MNB rates for $currency on $date" }
                    sameDay.first()
                }
            }
    }

    /**
     * The latest rate published on or before [date]. The rate published on [date] itself counts as in
     * force on that day: invoices carry dates, not times, so the intraday publication time is ignored.
     */
    fun rateInForce(
        currency: CurrencyCode,
        date: LocalDate,
        basis: Text =
            Template("fx.basis.inForce", "MNB rate in force on {date}").text("date" to date),
    ): RateLookup {
        if (currency == Forint.HUF) {
            return RateLookup.Found(
                FxRate(Forint.HUF, date, BigDecimal.ONE),
                date,
                Template("fx.basis.huf", "forint amount, no conversion").text(),
            )
        }
        val series = byCurrency[currency].orEmpty()
        for (back in 0L..MAX_DAYS_BACK) {
            series[date.minusDays(back)]?.let { return RateLookup.Found(it, date, basis) }
        }
        return RateLookup.Missing(
            Template(
                "issue.FX_RATE_MISSING",
                "No MNB {currency} rate on {date} or in the {days} {days|day|days} before it: fetch the missing rates",
            ).issue(blocking = true, "currency" to currency, "date" to date, "days" to MAX_DAYS_BACK),
        )
    }

    companion object {
        /** Longest stretch without an MNB publication is a holiday bridge of about five days; seven leaves margin. */
        const val MAX_DAYS_BACK = 7L
    }
}
