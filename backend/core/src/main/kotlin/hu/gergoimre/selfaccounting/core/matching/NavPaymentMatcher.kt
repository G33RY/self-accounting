package hu.gergoimre.selfaccounting.core.matching

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.TextList
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.money.Forint
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** An amount a filing says is payable: the return's payable figure in forints, with its working-day due date. */
data class PayableObligation(
    val id: String,
    val taxType: TaxType,
    val amount: Money,
    val dueDate: LocalDate,
    /** The payable as the owner reads it: its return and payment line, in the reader's language. */
    val description: Text,
)

data class NavPaymentMatch(
    val payment: BankClassification,
    val obligation: PayableObligation,
    /** Why this payment is taken to pay [obligation], shown to the owner. */
    val reason: Text,
) {
    /** Paid minus payable: negative is an underpayment, positive an overpayment. */
    val difference: Money get() = -payment.transaction.amount - obligation.amount
    val late: Boolean get() =
        payment.transaction.bookedAt
            .toLocalDate()
            .isAfter(obligation.dueDate)
}

data class NavPaymentResult(
    val matches: List<NavPaymentMatch>,
    val unmatchedPayments: List<BankClassification>,
    val unpaidObligations: List<PayableObligation>,
    val issues: List<Issue>,
)

/**
 * Pairs tax payments seen in the bank with the payable amounts of the filings, by tax type, amount
 * and due date. A payment is looked for within [windowDays] (default [WINDOW_DAYS]) of the due date;
 * two equally good obligations are a question, never a pick.
 */
object NavPaymentMatcher {
    const val WINDOW_DAYS = 60L

    fun match(
        classifications: List<BankClassification>,
        obligations: List<PayableObligation>,
        windowDays: Long = WINDOW_DAYS,
    ): NavPaymentResult {
        val payments =
            classifications
                .filter { it.category == BankCategory.TAX_PAYMENT }
                .mapNotNull { payment -> payment.taxType?.let { TaxPayment(payment, it) } }
                .sortedBy { it.transaction.bookedAt }
        val unpaid = obligations.filter { it.amount.requireCurrency(Forint.HUF).isPositive }.toMutableList()
        val matches = mutableListOf<NavPaymentMatch>()
        val unmatched = mutableListOf<BankClassification>()
        val issues = mutableListOf<Issue>()

        for (payment in payments) {
            val match = matchPayment(payment, unpaid, windowDays, issues)
            if (match == null) {
                unmatched += payment.classification
            } else {
                unpaid -= match.obligation
                matches += match
                issues += matchIssues(payment, match)
            }
        }
        return NavPaymentResult(matches, unmatched, unpaid, issues)
    }

    private class TaxPayment(
        val classification: BankClassification,
        val taxType: TaxType,
    ) {
        val transaction: BankTransaction get() = classification.transaction

        /** Params of the "{taxType} payment {amount#money:currency} on {date}" prefix of every issue. */
        val label: List<Pair<String, Any>>
            get() =
                listOf(
                    "taxType" to taxType.label,
                    "amount" to -transaction.amount,
                    "currency" to transaction.currency,
                    "date" to transaction.bookedAt.toLocalDate(),
                )
    }

    /** The one unpaid obligation [payment] pays; null, with the reason added to [issues], when there is none or several. */
    private fun matchPayment(
        payment: TaxPayment,
        unpaid: List<PayableObligation>,
        windowDays: Long,
        issues: MutableList<Issue>,
    ): NavPaymentMatch? {
        val tx = payment.transaction
        if (tx.currency != Forint.HUF) {
            issues += notInForints(payment)
            return null
        }
        val date = tx.bookedAt.toLocalDate()
        val candidates =
            unpaid.filter {
                it.taxType == payment.taxType &&
                    ChronoUnit.DAYS.between(it.dueDate, date) in -windowDays..windowDays
            }
        val exact = candidates.filter { it.amount.compareTo(-tx.amount) == 0 }
        return when {
            exact.size == 1 -> {
                NavPaymentMatch(
                    payment.classification,
                    exact.single(),
                    Template("navPayment.reason.exact", "same tax type and amount, due {due}").text("due" to exact.single().dueDate),
                )
            }

            exact.size > 1 -> {
                issues +=
                    Template(
                        "issue.NAV_PAYMENT_AMBIGUOUS.exact",
                        "{taxType} payment {amount#money:currency} on {date} fits {filings}: which filing does it pay?",
                    ).issue(blocking = false, payment.label + ("filings" to TextList(exact.map { it.description })))
                null
            }

            candidates.size == 1 -> {
                NavPaymentMatch(
                    payment.classification,
                    candidates.single(),
                    Template(
                        "navPayment.reason.onlyCandidate",
                        "{taxType}: the only payable due within {days} {days|day|days}; amount differs",
                    ).text("taxType" to payment.taxType.label, "days" to windowDays),
                )
            }

            candidates.size > 1 -> {
                issues +=
                    Template(
                        "issue.NAV_PAYMENT_AMBIGUOUS.notExact",
                        "{taxType} payment {amount#money:currency} on {date}: " +
                            "no payable of exactly this amount, several candidates ({filings})",
                    ).issue(blocking = false, payment.label + ("filings" to TextList(candidates.map { it.description })))
                null
            }

            else -> {
                issues +=
                    Template(
                        "issue.NAV_PAYMENT_UNEXPLAINED",
                        "{taxType} payment {amount#money:currency} on {date} matches no filing's payable amount: " +
                            "a payment for an unknown obligation?",
                    ).issue(blocking = false, payment.label)
                null
            }
        }
    }

    private fun notInForints(payment: TaxPayment): Issue =
        Template(
            "issue.NAV_PAYMENT_NOT_HUF",
            "{taxType} payment {amount#money:currency} on {date}: taxes are paid in forints (Tax Procedure Act § 66 (1))",
        ).issue(blocking = false, payment.label)

    /** A matched payment that differs from the payable amount or comes after the due date. */
    private fun matchIssues(
        payment: TaxPayment,
        match: NavPaymentMatch,
    ): List<Issue> =
        buildList {
            val label = payment.label
            val obligation = match.obligation
            if (!match.difference.isZero) {
                val template =
                    if (match.difference.isNegative) {
                        Template(
                            "issue.NAV_PAYMENT_AMOUNT_DIFFERS.underpaid",
                            "{taxType} payment {amount#money:currency} on {date} pays {filing} ({payable#money:currency}): " +
                                "underpaid by {difference#money:currency}",
                        )
                    } else {
                        Template(
                            "issue.NAV_PAYMENT_AMOUNT_DIFFERS.overpaid",
                            "{taxType} payment {amount#money:currency} on {date} pays {filing} ({payable#money:currency}): " +
                                "overpaid by {difference#money:currency}",
                        )
                    }
                add(
                    template.issue(
                        blocking = false,
                        label +
                            listOf(
                                "filing" to obligation.description,
                                "payable" to obligation.amount,
                                "difference" to match.difference.abs(),
                            ),
                    ),
                )
            }
            if (match.late) {
                add(
                    Template(
                        "issue.NAV_PAYMENT_LATE",
                        "{taxType} payment {amount#money:currency} on {date} pays {filing} after its due date {due}: " +
                            "a late-payment surcharge (késedelmi pótlék) may be charged (Tax Procedure Act § 206 (1))",
                    ).issue(blocking = false, label + listOf("filing" to obligation.description, "due" to obligation.dueDate)),
                )
            }
        }
}
