package hu.gergoimre.selfaccounting.core.reserve

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.hipa.HipaEngine
import hu.gergoimre.selfaccounting.core.hipa.HipaInput
import hu.gergoimre.selfaccounting.core.hipa.HipaMethod
import hu.gergoimre.selfaccounting.core.hipa.HipaResult
import hu.gergoimre.selfaccounting.core.hipa.HipaReturnReason
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.time.lastDayOfYear
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.Year
import java.time.temporal.ChronoUnit

/**
 * The money to keep aside on a day: what is owed and not paid yet. Returns exist only for periods
 * that have ended, so the running periods are estimated and nothing is counted twice:
 * [unpaidReturns] (every return computed and not paid), [vatSoFar] (the open VAT period's invoices
 * so far), the running [quarter]'s SZJA advance, TB and szocho, and the HIPA accrued this year less
 * the advance paid.
 */
data class TaxReserve(
    val quarter: Quarter,
    val unpaidReturns: Money,
    val vatSoFar: Money,
    val personalIncomeTax: Money,
    val socialSecurity: Money,
    val socialContributionTax: Money,
    val localBusinessTax: Money,
    /** How [localBusinessTax] is worked out, for the owner; null while the HIPA cannot be computed. */
    val localBusinessTaxBasis: Text?,
    /** The blocking issues of the átalány and HIPA engines: the estimate is incomplete. */
    val blockingIssues: List<Issue>,
    /** Computed with provisional rules for the year. */
    val provisional: Boolean,
) {
    val contributions: Money get() = personalIncomeTax + socialSecurity + socialContributionTax
    val total: Money get() = unpaidReturns + vatSoFar + contributions + localBusinessTax
    val blocked: Boolean get() = blockingIssues.isNotEmpty()
}

/** Works out the [TaxReserve]; the one place the amount to keep aside is defined. */
class TaxReserves(
    ruleBook: RuleBook,
) {
    private val atalanyEngine = AtalanyEngine(ruleBook)
    private val hipaEngine = HipaEngine(ruleBook)

    /**
     * The reserve on [today] from the year's [revenue], the returns not paid yet, the open VAT
     * period's payable so far and the HIPA advance paid for the year.
     */
    fun on(
        profile: TaxpayerProfile,
        today: LocalDate,
        revenue: List<RevenueItem>,
        unpaidReturns: Money,
        vatSoFar: Money,
        hipaAdvancePaid: Money,
    ): TaxReserve {
        val upToToday = revenue.filter { !it.creditDate.isAfter(today) }
        val atalany = atalanyEngine.computeYear(profile, today.year, upToToday)
        val quarter = atalany.quarters.firstOrNull { it.quarter == Quarter.of(today) }
        val hipa = hipaAccrued(profile, today, upToToday, hipaAdvancePaid)
        return TaxReserve(
            quarter = Quarter.of(today),
            unpaidReturns = unpaidReturns,
            vatSoFar = vatSoFar,
            personalIncomeTax = quarter?.personalIncomeTaxAdvance ?: Forint.ZERO,
            socialSecurity = quarter?.socialSecurity ?: Forint.ZERO,
            socialContributionTax = quarter?.socialContributionTax ?: Forint.ZERO,
            localBusinessTax = hipa.accrued,
            localBusinessTaxBasis = hipa.basis,
            blockingIssues = (atalany.issues + hipa.issues).filter { it.blocking },
            provisional = atalany.provisionalInputs.isNotEmpty(),
        )
    }

    private class HipaAccrual(
        val issues: List<Issue>,
        val accrued: Money,
        val basis: Text?,
    )

    /** The HIPA accrued by [today] on the year's revenue projected by elapsed days, less the advance paid. */
    private fun hipaAccrued(
        profile: TaxpayerProfile,
        today: LocalDate,
        upToToday: List<RevenueItem>,
        hipaAdvancePaid: Money,
    ): HipaAccrual {
        val year = today.year
        val yearStart = maxOf(LocalDate.of(year, 1, 1), profile.businessStart)
        val elapsed = ChronoUnit.DAYS.between(yearStart, today) + 1
        val yearEnd = minOf(lastDayOfYear(year), profile.businessEnd ?: lastDayOfYear(year))
        val liable = ChronoUnit.DAYS.between(yearStart, yearEnd) + 1
        val revenueSoFar = upToToday.filter { it.creditDate.year == year }.map { it.netAmountHuf }.sum(Forint.HUF)
        val projected = (revenueSoFar * BigDecimal.valueOf(liable)).div(elapsed, 0, RoundingMode.HALF_UP)
        val hipa = hipaEngine.compute(profile, HipaInput(year, projected, HipaMethod.BANDED, hipaAdvancePaid, refundRequested = false))
        // Two roundings on purpose: two digits, then whole forints (kept as found, review D8).
        val share = (hipa.tax * BigDecimal.valueOf(elapsed)).div(liable, 2, RoundingMode.HALF_UP).toWholeForint()
        val accrued = maxOf(Forint.ZERO, share - hipaAdvancePaid)
        return HipaAccrual(hipa.issues, accrued, basis(hipa, elapsed, share, accrued))
    }

    /**
     * How the HIPA part is worked out, for the owner: the banded base does not follow the revenue, so a
     * small revenue still sets aside the band's tax. In the first year the method is still to be
     * chosen, so the general method is named next to it. Null while no band applies.
     */
    private fun basis(
        hipa: HipaResult,
        elapsed: Long,
        share: Money,
        accrued: Money,
    ): Text? {
        val band = hipa.band ?: return null
        if (hipa.shares.isEmpty()) return null
        val params =
            listOf(
                "base" to band.base,
                "revenueUpTo" to band.revenueUpTo,
                "rates" to hipa.shares.joinToString { "${it.municipality.name} ${percent(it.municipality.hipaRate)}%" },
                "liableDays" to hipa.liableDays,
                "yearDays" to Year.of(hipa.year).length(),
                "tax" to hipa.tax,
                "share" to share,
                "elapsedDays" to elapsed,
                "advancePaid" to hipa.advancePaid,
                "accrued" to accrued,
            )
        return if (HipaReturnReason.FIRST_YEAR_METHOD_CHOICE in hipa.returnReasons) {
            Template(
                "reserve.hipaBasis.firstYear",
                "Local business tax (HIPA) is set aside with the banded base (Local Tax Act § 39/A), which does not depend on how " +
                    "much you invoice: " +
                    "a fixed {base#huf} for a yearly revenue up to {revenueUpTo#huf}, at {rates}, pro-rated to the {liableDays} of " +
                    "{yearDays} {yearDays|day|days} the business is liable this year (§ 39/A (3)). " +
                    "That is {tax#huf} for the year and {share#huf} " +
                    "for the {elapsedDays} {elapsedDays|day|days} so far; less the {advancePaid#huf} advance paid, {accrued#huf}. " +
                    "In the first year no advance is due (Local Tax Act § 41 (4) b)), and the " +
                    "method is chosen in this year's local business tax return " +
                    "(§ 39/A (4) a)): under the general method (Local Tax Act § 39) the base is the " +
                    "net revenue less goods sold, materials " +
                    "and subcontractors, much less on a small revenue. The app computes only the banded method.",
            ).text(params)
        } else {
            Template(
                "reserve.hipaBasis",
                "Local business tax (HIPA) is set aside with the banded base (Local Tax Act § 39/A), which does not depend on how " +
                    "much you invoice: " +
                    "a fixed {base#huf} for a yearly revenue up to {revenueUpTo#huf}, at {rates}, pro-rated to the {liableDays} of " +
                    "{yearDays} {yearDays|day|days} the business is liable this year (§ 39/A (3)). " +
                    "That is {tax#huf} for the year and {share#huf} " +
                    "for the {elapsedDays} {elapsedDays|day|days} so far; less the {advancePaid#huf} advance paid, {accrued#huf}.",
            ).text(params)
        }
    }
}

/** A rate given as a fraction (0.02) as the percent people write (2). */
private fun percent(rate: BigDecimal): String = rate.movePointRight(2).stripTrailingZeros().toPlainString()
