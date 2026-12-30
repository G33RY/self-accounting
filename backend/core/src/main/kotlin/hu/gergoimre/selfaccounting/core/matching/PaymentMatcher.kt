package hu.gergoimre.selfaccounting.core.matching

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.NameKey
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import java.time.LocalDate
import java.time.LocalDateTime

/** Part of one bank row applied to one invoice, in the invoice currency (always the row's currency). */
data class PaymentAllocation(
    val invoice: InvoiceFacts,
    val amount: Money,
)

data class PaymentMatch(
    val transaction: BankTransaction,
    val allocations: List<PaymentAllocation>,
    /** Why the match is trusted, shown to the owner. */
    val reason: Text,
)

/**
 * Money the owner received in cash for an outbound invoice, in the invoice's currency ([invoiceId]
 * is [InvoiceFacts.id]; [key] names the payment in revenue references). Received is revenue like a
 * credit (Szja tv. 9. § (2) a): "befolyt").
 */
data class CashPayment(
    val invoiceId: String,
    val date: LocalDate,
    val amount: Money,
    val key: String,
)

/** The part of a [payment] that counts on its invoice: all of it, or what bank credits and earlier cash left open. */
data class CashAllocation(
    val payment: CashPayment,
    val allocation: PaymentAllocation,
)

data class OpenInvoice(
    val invoice: InvoiceFacts,
    val paid: Money,
) {
    val remaining: Money get() = invoice.grossTotal - paid
}

data class InvoiceMatchResult(
    val matches: List<PaymentMatch>,
    val unmatchedTransactions: List<BankTransaction>,
    /** Invoices not fully paid: open receivables (outbound) or payables (inbound). */
    val openInvoices: List<OpenInvoice>,
    val issues: List<Issue>,
    /** The cash payments that count, each at most what was still open on its day. */
    val cash: List<CashAllocation> = emptyList(),
)

/**
 * How far a payment may precede the invoice date. Zero for customer payments; card-paid subscriptions
 * are charged a little before the supplier's invoice is dated, which is a matching heuristic, not law.
 */
data class MatchingPolicy(
    val paymentMayPrecedeIssueByDays: Long,
) {
    companion object {
        val CREDITS = MatchingPolicy(0)
        val DEBITS = MatchingPolicy(7)
    }
}

/**
 * Pairs bank rows with invoices by gross amount, currency, date and normalised partner name. It
 * never picks between two equally good candidates and never matches on amount alone: those become
 * questions. Rows are applied in booking order so partial payments add up per invoice. Credits the
 * owner linked and cash the owner recorded are not matched but take their part of the invoice on
 * their day (bank rows before cash on the same day), so bank and cash together never pay more than
 * the invoice.
 */
class PaymentMatcher(
    private val memory: SupplierMemory,
) {
    /**
     * Customer payments (credits) against OUTBOUND invoices. [alreadyPaid] carries earlier periods'
     * payments by invoice id; [linked] are credits the owner linked to an invoice, returned among the
     * matches as they are; [cash] the cash payments the owner recorded.
     */
    fun matchCredits(
        credits: List<BankTransaction>,
        outbound: List<InvoiceFacts>,
        alreadyPaid: Map<String, Money> = emptyMap(),
        cash: List<CashPayment> = emptyList(),
        linked: List<PaymentMatch> = emptyList(),
    ): InvoiceMatchResult =
        match(
            credits.filter {
                it.amount.isPositive
            },
            outbound.filter { it.direction == InvoiceDirection.OUTBOUND },
            alreadyPaid,
            MatchingPolicy.CREDITS,
            Received(cash, linked),
        )

    /** Our payments (debits) against INBOUND invoices. */
    fun matchDebits(
        debits: List<BankTransaction>,
        inbound: List<InvoiceFacts>,
        alreadyPaid: Map<String, Money> = emptyMap(),
    ): InvoiceMatchResult =
        match(
            debits.filter {
                it.amount.isNegative
            },
            inbound.filter { it.direction == InvoiceDirection.INBOUND },
            alreadyPaid,
            MatchingPolicy.DEBITS,
        )

    /** Payments the owner decided: cash received and credits linked by hand. */
    private class Received(
        val cash: List<CashPayment> = emptyList(),
        val linked: List<PaymentMatch> = emptyList(),
    )

    /** One step of the timeline: a bank row to match, a credit the owner linked, or cash (after the day's bank rows). */
    private sealed class Step(
        val date: LocalDate,
        val order: Int,
        val at: LocalDateTime,
        val startedAt: LocalDateTime,
    ) {
        class Row(
            val tx: BankTransaction,
        ) : Step(tx.bookedAt.toLocalDate(), BANK_FIRST, tx.bookedAt, tx.startedAt)

        class Linked(
            val match: PaymentMatch,
        ) : Step(match.transaction.bookedAt.toLocalDate(), BANK_FIRST, match.transaction.bookedAt, match.transaction.startedAt)

        class Cash(
            val payment: CashPayment,
        ) : Step(payment.date, CASH_AFTER_BANK, payment.date.atStartOfDay(), payment.date.atStartOfDay())
    }

    /** What has been paid on each invoice so far, and what the timeline produced. */
    private class Ledger(
        val invoices: List<InvoiceFacts>,
        alreadyPaid: Map<String, Money>,
    ) {
        val paid = invoices.associate { it.id to (alreadyPaid[it.id] ?: Money.zero(it.currency)) }.toMutableMap()
        val byId = invoices.associateBy { it.id }
        val matches = mutableListOf<PaymentMatch>()
        val cash = mutableListOf<CashAllocation>()
        val unmatched = mutableListOf<BankTransaction>()
        val issues = mutableListOf<Issue>()

        fun remaining(invoice: InvoiceFacts): Money = invoice.grossTotal - paid.getValue(invoice.id)

        fun pay(allocations: List<PaymentAllocation>) =
            allocations.forEach { a -> paid.computeIfPresent(a.invoice.id) { _, p -> p + a.amount } }
    }

    private fun match(
        transactions: List<BankTransaction>,
        invoices: List<InvoiceFacts>,
        alreadyPaid: Map<String, Money>,
        policy: MatchingPolicy,
        received: Received = Received(),
    ): InvoiceMatchResult {
        val ledger = Ledger(invoices, alreadyPaid)
        val steps =
            transactions.map { Step.Row(it) } + received.linked.map { Step.Linked(it) } + received.cash.map { Step.Cash(it) }
        for (step in steps.sortedWith(compareBy<Step>({ it.date }, { it.order }, { it.at }, { it.startedAt }))) {
            when (step) {
                is Step.Row -> {
                    matchRow(step.tx, ledger, policy)
                }

                is Step.Linked -> {
                    ledger.pay(step.match.allocations)
                    ledger.matches += step.match
                }

                is Step.Cash -> {
                    receiveCash(step.payment, ledger)
                }
            }
        }
        val openInvoices = invoices.map { OpenInvoice(it, ledger.paid.getValue(it.id)) }.filter { !it.remaining.isZero }
        openInvoices.filter { it.remaining.isNegative }.forEach {
            ledger.issues +=
                Template("issue.INVOICE_OVERPAID", "Invoice {invoice} ({partner}) is overpaid by {overpaid#money:currency}").issue(
                    blocking = false,
                    "invoice" to it.invoice.number,
                    "partner" to it.invoice.partnerName,
                    "overpaid" to -it.remaining,
                    "currency" to it.invoice.currency,
                )
        }
        return InvoiceMatchResult(ledger.matches, ledger.unmatched, openInvoices, ledger.issues, ledger.cash)
    }

    /** Matches one bank row against the invoices still open, or leaves it unmatched with a question when one is due. */
    private fun matchRow(
        tx: BankTransaction,
        ledger: Ledger,
        policy: MatchingPolicy,
    ) {
        val amount = tx.amount.abs()
        val date = tx.bookedAt.toLocalDate()
        val open =
            ledger.invoices.filter {
                ledger.remaining(it).isPositive &&
                    !date.isBefore(it.issueDate.minusDays(policy.paymentMayPrecedeIssueByDays))
            }
        val sameCurrency = open.filter { it.currency == tx.currency }
        when (val outcome = decide(tx, amount, sameCurrency, ledger::remaining)) {
            is Outcome.Matched -> {
                ledger.pay(outcome.allocations)
                ledger.matches += PaymentMatch(tx, outcome.allocations, outcome.reason)
            }

            is Outcome.Question -> {
                ledger.unmatched += tx
                ledger.issues += outcome.template.issue(blocking = false, row(tx, date) + outcome.params)
            }

            Outcome.NoCandidate -> {
                ledger.unmatched += tx
                val otherCurrency = open.filter { it.currency != tx.currency && nameMatches(tx, it) }
                if (otherCurrency.isNotEmpty()) {
                    ledger.issues +=
                        Template(
                            "issue.CROSS_CURRENCY_PAYMENT",
                            "Bank row {amount#money:currency} on {date} '{description}': " +
                                "the partner has open invoices in another currency ({invoices}); " +
                                "the bank converted, so confirm the match by hand",
                        ).issue(blocking = false, row(tx, date) + ("invoices" to list(otherCurrency)))
                }
            }
        }
    }

    /** Counts [payment] on its invoice; cash for an invoice not among those matched is the caller's to report. */
    private fun receiveCash(
        payment: CashPayment,
        ledger: Ledger,
    ) {
        val invoice = ledger.byId[payment.invoiceId] ?: return
        cashAllocation(payment, invoice, ledger.remaining(invoice), ledger.issues)?.let {
            ledger.pay(listOf(it.allocation))
            ledger.cash += it
        }
    }

    /** [payment] up to [open]; what goes beyond it blocks, as bank and cash would then count more than the invoice. */
    private fun cashAllocation(
        payment: CashPayment,
        invoice: InvoiceFacts,
        open: Money,
        issues: MutableList<Issue>,
    ): CashAllocation? {
        if (payment.amount > open) {
            issues +=
                Template(
                    "issue.CASH_PAYMENT_EXCEEDS_INVOICE",
                    "Cash payment {amount#money:currency} on {date} for {invoice}: only {open#money:currency} was still open " +
                        "after the bank credits, so the rest is not counted. Correct or remove the cash payment",
                ).issue(
                    blocking = true,
                    "amount" to payment.amount,
                    "currency" to invoice.currency,
                    "date" to payment.date,
                    "invoice" to invoice.number,
                    "open" to if (open.isPositive) open else Money.zero(invoice.currency),
                )
        }
        val counted = if (payment.amount > open) open else payment.amount
        return if (counted.isPositive) CashAllocation(payment, PaymentAllocation(invoice, counted)) else null
    }

    private sealed interface Outcome {
        data class Matched(
            val allocations: List<PaymentAllocation>,
            val reason: Text,
        ) : Outcome

        /** [template] starts with the bank-row prefix of [row]; [params] fill the rest. */
        class Question(
            val template: Template,
            vararg params: Pair<String, Any>,
        ) : Outcome {
            val params: List<Pair<String, Any>> = params.toList()
        }

        data object NoCandidate : Outcome
    }

    private fun decide(
        tx: BankTransaction,
        amount: Money,
        open: List<InvoiceFacts>,
        remaining: (InvoiceFacts) -> Money,
    ): Outcome {
        val referenced = open.filter { referencesNumber(tx, it) }
        if (referenced.isNotEmpty()) {
            return settle(
                referenced,
                amount,
                remaining,
                Template("payment.why.invoiceNumber", "invoice number in the payment description").text(),
            )
        }
        val named = open.filter { nameMatches(tx, it) }
        val exact = named.filter { remaining(it).compareTo(amount) == 0 }
        return when {
            exact.size == 1 -> {
                Outcome.Matched(
                    listOf(PaymentAllocation(exact.single(), amount)),
                    Template("payment.reason.sameAmount", "same amount, currency and partner name").text(),
                )
            }

            exact.size > 1 -> {
                Outcome.Question(
                    Template(
                        "issue.PAYMENT_AMBIGUOUS.sameAmount",
                        "Bank row {amount#money:currency} on {date} '{description}': " +
                            "{count} open {count|invoice|invoices} of the partner {count|has|have} " +
                            "exactly this amount ({invoices}): which one?",
                    ),
                    "count" to exact.size,
                    "invoices" to list(exact),
                )
            }

            named.isNotEmpty() -> {
                settle(named, amount, remaining, Template("payment.why.openInvoices", "the partner's open invoices").text())
            }

            else -> {
                val byAmount = open.filter { remaining(it).compareTo(amount) == 0 }
                if (byAmount.isEmpty()) {
                    Outcome.NoCandidate
                } else {
                    Outcome.Question(
                        Template(
                            "issue.PAYMENT_NAME_MISMATCH",
                            "Bank row {amount#money:currency} on {date} '{description}': " +
                                "amount matches {invoices} but the name does not; confirm or record the name as an alias",
                        ),
                        "invoices" to list(byAmount),
                    )
                }
            }
        }
    }

    /** One candidate takes a full or partial payment; several are matched only if the payment settles all of them exactly. */
    private fun settle(
        candidates: List<InvoiceFacts>,
        amount: Money,
        remaining: (InvoiceFacts) -> Money,
        why: Text,
    ): Outcome {
        if (candidates.size == 1) {
            val invoice = candidates.single()
            val left = remaining(invoice)
            return when {
                left.compareTo(amount) == 0 -> {
                    Outcome.Matched(
                        listOf(PaymentAllocation(invoice, amount)),
                        Template("payment.reason.full", "pays {invoice} in full ({why})").text("invoice" to invoice.number, "why" to why),
                    )
                }

                left > amount -> {
                    Outcome.Matched(
                        listOf(PaymentAllocation(invoice, amount)),
                        Template(
                            "payment.reason.partial",
                            "partial payment of {invoice}, {open#money:currency} was open ({why})",
                        ).text("invoice" to invoice.number, "open" to left, "currency" to invoice.currency, "why" to why),
                    )
                }

                else -> {
                    Outcome.Question(
                        Template(
                            "issue.PAYMENT_EXCEEDS_INVOICE",
                            "Bank row {amount#money:currency} on {date} '{description}': " +
                                "pays {paid#money:currency} but {invoice} has only {open#money:currency} open ({why})",
                        ),
                        "paid" to amount,
                        "invoice" to invoice.number,
                        "open" to left,
                        "why" to why,
                    )
                }
            }
        }
        val total = candidates.map(remaining).sum(amount.currency)
        return if (total.compareTo(amount) == 0) {
            Outcome.Matched(
                candidates.map { PaymentAllocation(it, remaining(it)) },
                Template("payment.reason.together", "settles {count} {count|invoice|invoices} together ({why})").text(
                    "count" to candidates.size,
                    "why" to why,
                ),
            )
        } else {
            Outcome.Question(
                Template(
                    "issue.PAYMENT_AMBIGUOUS.notExact",
                    "Bank row {amount#money:currency} on {date} '{description}': {count} candidate {count|invoice|invoices} ({invoices}) " +
                        "and the amount does not settle them exactly: which one(s)?",
                ),
                "count" to candidates.size,
                "invoices" to list(candidates),
            )
        }
    }

    private fun nameMatches(
        tx: BankTransaction,
        invoice: InvoiceFacts,
    ): Boolean {
        val payer = memory.canonicalName(NameKey.of(tx.counterparty ?: tx.description))
        val partner = memory.canonicalName(NameKey.of(invoice.partnerName))
        if (payer.isEmpty() || partner.isEmpty()) return false
        return payer == partner || payer.startsWith("$partner ") || partner.startsWith("$payer ")
    }

    /** Invoice numbers shorter than four characters are too likely to occur by chance. */
    private fun referencesNumber(
        tx: BankTransaction,
        invoice: InvoiceFacts,
    ): Boolean {
        val number = invoice.number.filter(Char::isLetterOrDigit).uppercase()
        return number.length >= MIN_REFERENCED_NUMBER_LENGTH && number in tx.description.filter(Char::isLetterOrDigit).uppercase()
    }

    /** Params of the "Bank row {amount#money:currency} on {date} '{description}'" prefix of every question. */
    private fun row(
        tx: BankTransaction,
        date: LocalDate,
    ): List<Pair<String, Any>> = listOf("amount" to tx.amount, "currency" to tx.currency, "date" to date, "description" to tx.description)

    private fun list(invoices: List<InvoiceFacts>) = invoices.joinToString { "${it.number} ${it.grossTotal.amount} ${it.currency}" }

    private companion object {
        const val MIN_REFERENCED_NUMBER_LENGTH = 4
        const val BANK_FIRST = 0
        const val CASH_AFTER_BANK = 1
    }
}
