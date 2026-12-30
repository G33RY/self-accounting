package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Template
import java.time.LocalDate

/**
 * The supply date of a period-billed invoice with no period of its own whose lines print theirs. The
 * invoice as a whole decides, never a line. Lines that all bill one period make it the invoice's
 * period, dated by [SupplyDates]' own Áfa tv. 58. § rule (passed in, so that rule has one owner).
 * Lines billing different periods each are a 58. § supply of their own, which the app does not split:
 * the owner decided ("use the invoice's issue date instead of the billed span") that the whole invoice
 * then takes the supply date printed on it, or else its issue date. The owner's own date, which wins
 * over both, is [SupplyDates]' to apply.
 */
internal object LinePeriodSupplyDates {
    fun determine(
        terms: SupplyTerms,
        supplyOf: (BillingPeriod) -> SupplyDate,
        waiting: () -> SupplyDate,
    ): SupplyDate {
        val periods = terms.linePeriods.distinct()
        val single = periods.singleOrNull()
        val printed = terms.printedSupplyDate
        return when {
            periods.all { it == null } -> waiting()
            single != null -> supplyOf(single)
            printed != null -> supply(printed, SupplyDateRule.LINE_PERIODS_PRINTED, PRINTED)
            else -> supply(terms.issueDate, SupplyDateRule.LINE_PERIODS_ISSUE_DATE, ISSUE_DATE)
        }
    }

    private fun supply(
        date: LocalDate,
        rule: SupplyDateRule,
        template: Template,
    ) = SupplyDate.Determined(date, rule, template.text("date" to date), periodic = true, prepayment = false)

    private val PRINTED =
        Template(
            "supplyDate.rule.LINE_PERIODS_PRINTED",
            "{date}: its lines bill different periods, so the whole invoice takes the supply date printed on it (owner's decision)",
        )

    private val ISSUE_DATE =
        Template(
            "supplyDate.rule.LINE_PERIODS_ISSUE_DATE",
            "{date}: its lines bill different periods, so the whole invoice takes its issue date (owner's decision)",
        )
}
