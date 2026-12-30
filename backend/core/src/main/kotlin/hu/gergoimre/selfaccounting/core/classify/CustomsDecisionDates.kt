package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Template
import java.time.LocalDate

/**
 * The date of a customs decision's import VAT, which bills no supply (Áfa tv. 155. §): it is deducted
 * with the decision and the proof that the tax was paid (120. § c), 127. § (1) c) ca)), so on the
 * decision's day, or the payment day when that is later. Without the payment day it waits. The owner's
 * own date wins, applied by [SupplyDates] ([ownerSet]).
 */
internal object CustomsDecisionDates {
    fun determine(
        terms: SupplyTerms,
        ownerSet: (LocalDate) -> SupplyDate,
    ): SupplyDate {
        terms.ownerDate?.let { return ownerSet(it) }
        val paid =
            terms.paidDate
                ?: return SupplyDate.Undetermined(UNPAID.issue(blocking = true, "number" to terms.number), SupplyDateGap.IMPORT_VAT_PAID)
        val date = maxOf(terms.issueDate, paid)
        return SupplyDate.Determined(
            date,
            SupplyDateRule.CUSTOMS_DECISION,
            DATED.text("date" to date),
            periodic = false,
            prepayment = false,
        )
    }

    private val DATED =
        Template(
            "supplyDate.rule.CUSTOMS_DECISION",
            "{date}: import VAT set by a customs decision, deducted on the decision's day or, if later, the day the tax was paid " +
                "(VAT Act § 120 c), § 127 (1) c))",
        )

    private val UNPAID =
        Template(
            "issue.SUPPLY_DATE_UNKNOWN.importVatPaid",
            "Customs decision {number}: its import VAT is deducted once paid (VAT Act § 127 (1) c)); set the day you paid it",
        )
}
