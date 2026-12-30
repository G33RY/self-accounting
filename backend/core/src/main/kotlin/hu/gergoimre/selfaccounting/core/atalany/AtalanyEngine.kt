package hu.gergoimre.selfaccounting.core.atalany

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.SplitRemainder
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import hu.gergoimre.selfaccounting.core.profile.IncomeTaxRegime
import hu.gergoimre.selfaccounting.core.profile.InsuranceStatus
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.TaxYearRules
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.time.lastDayOfYear
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.Year
import java.time.YearMonth

/**
 * One item of átalányadó revenue: the net (VAT-exclusive) HUF amount, recognised on the day it was
 * credited (Szja tv. 4. sz. melléklet 1.), with the cost ratio of the activity it belongs to.
 */
data class RevenueItem(
    val creditDate: LocalDate,
    val netAmountHuf: Money,
    val costRatio: BigDecimal,
    val reference: String,
)

/** TB járulék and szocho for one month of the 2658 return. */
data class MonthContribution(
    val month: YearMonth,
    /** This month's share of the quarter's taxable income (göngyölítés). */
    val actualBase: Money,
    /** Minimum base owed for the main-job days of this month (0 for a full second-job month). */
    val minimumBase: Money,
    val base: Money,
    val socialSecurity: Money,
    val socialContributionTax: Money,
)

data class QuarterResult(
    val quarter: Quarter,
    val revenueCumulative: Money,
    val incomeCumulative: Money,
    val taxableCumulative: Money,
    val quarterTaxable: Money,
    val personalIncomeTaxAdvance: Money,
    val months: List<MonthContribution>,
) {
    val socialSecurity: Money get() = months.map { it.socialSecurity }.sum(Forint.HUF)
    val socialContributionTax: Money get() = months.map { it.socialContributionTax }.sum(Forint.HUF)
}

data class AtalanyYearResult(
    val year: Int,
    val quarters: List<QuarterResult>,
    /** Revenue cap pro-rated for the days the business was active in the year (Szja tv. 50. § (8)). */
    val revenueCap: Money,
    val revenueTotal: Money,
    /** Revenue still receivable before the tax-free part is used up, at the general cost ratio. */
    val revenueLeftTaxFree: Money,
    val issues: List<Issue>,
    val provisionalInputs: List<String>,
) {
    val isBlocked: Boolean get() = issues.any { it.blocking }
}

/**
 * Átalányadó (Szja tv. VI/A. fejezet) quarterly computation with the cumulative (göngyölítéses)
 * method from NAV 100. füzet: the tax-free part is used up once per year, cumulatively; the SZJA
 * advance and the TB/szocho base of a quarter are the growth of the cumulative taxable income.
 *
 * Contributions are computed month by month so a change between second-job and main-job status in
 * the middle of a month pro-rates the minimum base at 1/30 per day (Tbj. 40. §, Szocho tv. 8–9. §).
 */
class AtalanyEngine(
    private val ruleBook: RuleBook,
) {
    fun computeYear(
        profile: TaxpayerProfile,
        year: Int,
        revenue: List<RevenueItem>,
    ): AtalanyYearResult {
        val rules = ruleBook.forYear(year)
        revenue.forEach { it.netAmountHuf.requireCurrency(Forint.HUF) }
        val issues = mutableListOf<Issue>()
        issues += profile.overlapIssues()

        val activeDays = days(LocalDate.of(year, 1, 1), lastDayOfYear(year)).filter(profile::isActiveOn)
        checkProfileCoverage(profile, activeDays, issues)

        val items = revenue.filter { it.creditDate.year == year }
        issues += revenueItemIssues(profile, rules, year, items)
        val quarters = quarterResults(profile, rules, year, activeDays, items, issues)

        val revenueTotal = items.map { it.netAmountHuf }.sum(Forint.HUF)
        val cap = (rules.atalanyRevenueCap.value * activeDays.size).div(Year.of(year).length(), 0, RoundingMode.HALF_UP)
        if (revenueTotal > cap) {
            issues +=
                Template(
                    "issue.REVENUE_CAP_EXCEEDED",
                    "Revenue {revenue#huf} exceeds the pro-rated flat-rate revenue cap {cap#huf}: the regime is lost for the whole year",
                ).issue(blocking = true, "revenue" to revenueTotal, "cap" to cap)
        }
        val incomeTotal = items.map { income(it) }.sum(Forint.HUF)
        val incomeLeft = maxOf(Forint.ZERO, rules.taxFreeIncome.value - incomeTotal)
        val revenueLeft = incomeLeft.div(BigDecimal.ONE - rules.generalCostRatio, 0, RoundingMode.DOWN)

        return AtalanyYearResult(
            year = year,
            quarters = quarters,
            revenueCap = cap,
            revenueTotal = revenueTotal,
            revenueLeftTaxFree = revenueLeft,
            issues = issues,
            provisionalInputs = rules.provisionalInputs(),
        )
    }

    private fun revenueItemIssues(
        profile: TaxpayerProfile,
        rules: TaxYearRules,
        year: Int,
        items: List<RevenueItem>,
    ): List<Issue> {
        val outsideActivity =
            items.filterNot { profile.isActiveOn(it.creditDate) }.map {
                Template("issue.REVENUE_OUTSIDE_ACTIVITY", "Revenue {reference} on {date} is outside the active period")
                    .issue(blocking = true, "reference" to it.reference, "date" to it.creditDate)
            }
        val unknownCostRatio =
            items.filter { it.costRatio !in rules.costRatios.value }.map {
                Template("issue.UNKNOWN_COST_RATIO", "Revenue {reference} uses cost ratio {costRatio}, not allowed in {year}")
                    .issue(blocking = true, "reference" to it.reference, "costRatio" to it.costRatio, "year" to year)
            }
        return outsideActivity + unknownCostRatio
    }

    /** The cumulative figures of each active quarter; a quarter's advance base is the growth of the taxable income. */
    private fun quarterResults(
        profile: TaxpayerProfile,
        rules: TaxYearRules,
        year: Int,
        activeDays: List<LocalDate>,
        items: List<RevenueItem>,
        issues: MutableList<Issue>,
    ): List<QuarterResult> {
        var previousTaxable = Forint.ZERO
        return Quarter
            .allOf(year)
            .filter { q -> activeDays.any { q.contains(it) } }
            .map { quarter ->
                val upToQuarter = items.filter { !it.creditDate.isAfter(quarter.lastDay) }
                val revenueCum = upToQuarter.map { it.netAmountHuf }.sum(Forint.HUF)
                val incomeCum = upToQuarter.map { income(it) }.sum(Forint.HUF).toWholeForint()
                val taxableCum = maxOf(Forint.ZERO, incomeCum - rules.taxFreeIncome.value)
                val quarterTaxable = taxableCum - previousTaxable
                previousTaxable = taxableCum
                QuarterResult(
                    quarter = quarter,
                    revenueCumulative = revenueCum,
                    incomeCumulative = incomeCum,
                    taxableCumulative = taxableCum,
                    quarterTaxable = quarterTaxable,
                    personalIncomeTaxAdvance = (quarterTaxable * rules.personalIncomeTaxRate.value).toWholeForint(),
                    months = monthContributions(profile, rules, quarter, quarterTaxable, issues),
                )
            }
    }

    private fun income(item: RevenueItem): Money = item.netAmountHuf * (BigDecimal.ONE - item.costRatio)

    private fun checkProfileCoverage(
        profile: TaxpayerProfile,
        activeDays: List<LocalDate>,
        issues: MutableList<Issue>,
    ) {
        val noRegime = activeDays.filter { profile.regimeOn(it) == null }
        if (noRegime.isNotEmpty()) {
            issues +=
                Template("issue.REGIME_MISSING", "No income tax regime recorded for {from}..{to}")
                    .issue(blocking = true, "from" to noRegime.first(), "to" to noRegime.last())
        }
        val otherRegime = activeDays.mapNotNull { profile.regimeOn(it) }.filter { it != IncomeTaxRegime.ATALANY }.distinct()
        if (otherRegime.isNotEmpty()) {
            issues +=
                Template("issue.REGIME_UNSUPPORTED", "Regime {regimes} is not computed by this app; hand the year to an accountant")
                    .issue(blocking = true, "regimes" to otherRegime)
        }
        val noInsurance = activeDays.filter { profile.insuranceOn(it) == null }
        if (noInsurance.isNotEmpty()) {
            issues +=
                Template("issue.INSURANCE_MISSING", "No insurance status (second job / main job) recorded for {from}..{to}")
                    .issue(blocking = true, "from" to noInsurance.first(), "to" to noInsurance.last())
        }
        if (activeDays.any { profile.activitiesOn(it).isNullOrEmpty() }) {
            issues += Template("issue.ACTIVITY_MISSING", "Some active days have no registered activity").issue(blocking = true)
        }
    }

    private fun monthContributions(
        profile: TaxpayerProfile,
        rules: TaxYearRules,
        quarter: Quarter,
        quarterTaxable: Money,
        issues: MutableList<Issue>,
    ): List<MonthContribution> {
        val insuredMonths = quarter.months.filter { isInsuredInMonth(profile, it) }
        if (insuredMonths.isEmpty() && !quarterTaxable.isZero) {
            issues +=
                Template("issue.INCOME_IN_UNINSURED_QUARTER", "{quarter} has taxable income but no insured month to carry it")
                    .issue(blocking = true, "quarter" to quarter)
        }
        // Whole-forint shares; the remainder goes to the last share so they add up.
        val shares = if (insuredMonths.isEmpty()) emptyList() else quarterTaxable.split(insuredMonths.size, 0, SplitRemainder.LAST)
        return quarter.months.map { month ->
            val shareIndex = insuredMonths.indexOf(month)
            val actual = if (shareIndex >= 0) shares[shareIndex] else Forint.ZERO
            val minimum = minimumBase(profile, rules, month, issues)
            val base = maxOf(actual, minimum)
            MonthContribution(
                month = month,
                actualBase = actual,
                minimumBase = minimum,
                base = base,
                socialSecurity = (base * rules.socialSecurityContributionRate.value).toWholeForint(),
                socialContributionTax = (base * rules.socialContributionTaxRate.value).toWholeForint(),
            )
        }
    }

    /** Insured for at least one day: active and not suspended (NAV: divide by such months). */
    private fun isInsuredInMonth(
        profile: TaxpayerProfile,
        month: YearMonth,
    ): Boolean =
        days(month.atDay(1), month.atEndOfMonth()).any {
            profile.isActiveOn(it) && profile.insuranceOn(it) != InsuranceStatus.SUSPENDED
        }

    private fun minimumBase(
        profile: TaxpayerProfile,
        rules: TaxYearRules,
        month: YearMonth,
        issues: MutableList<Issue>,
    ): Money {
        val monthDays = days(month.atDay(1), month.atEndOfMonth())
        val statuses = monthDays.filter(profile::isActiveOn).map { profile.insuranceOn(it) }
        val fullySuspended = statuses.isNotEmpty() && statuses.all { it == InsuranceStatus.SUSPENDED }
        if (fullySuspended) return Forint.ZERO

        val partlySuspended = InsuranceStatus.SUSPENDED in statuses
        if (partlySuspended) {
            issues +=
                Template(
                    "issue.PARTIAL_SUSPENSION",
                    "{month} is partly suspended: the full monthly minimum is assumed for the suspended days; confirm",
                ).issue(blocking = false, "month" to month)
        }
        val liableDays = statuses.count { it == InsuranceStatus.MAIN_JOB || it == InsuranceStatus.SUSPENDED }
        if (liableDays == 0) return Forint.ZERO

        val mainActivity = monthDays.firstNotNullOfOrNull { profile.activitiesOn(it)?.firstOrNull() }
        val fullMinimum = rules.mainJobMinimumBase(mainActivity?.needsSecondaryQualification ?: true).value
        if (liableDays == monthDays.size) return fullMinimum
        val prorated = (fullMinimum * liableDays).div(DAYS_PER_MONTH, 0, RoundingMode.HALF_UP)
        return if (prorated > fullMinimum) fullMinimum else prorated
    }

    private fun days(
        from: LocalDate,
        to: LocalDate,
    ): List<LocalDate> = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()

    private companion object {
        /** The minimum base is pro-rated at 1/30 per day (Tbj. 40. §). */
        const val DAYS_PER_MONTH = 30
    }
}
