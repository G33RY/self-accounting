package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChange
import hu.gergoimre.selfaccounting.app.filing.internal.FilingFigures
import hu.gergoimre.selfaccounting.app.filing.internal.FilingPaymentMatchRepository
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.contentKey
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.matching.NavPaymentMatcher
import hu.gergoimre.selfaccounting.core.matching.NavPaymentResult
import hu.gergoimre.selfaccounting.core.matching.PayableObligation
import hu.gergoimre.selfaccounting.core.money.Forint
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate

data class PaymentMatchSummary(
    val matched: Int,
    val filingsPaid: Int,
    val alerts: Int,
)

/** One bank debit recorded against one payment line of a filing; a filing has one line per tax type. */
data class FilingPaymentMatch(
    val filingId: FilingId,
    val taxType: TaxType,
    val bankTransactionId: BankTransactionId,
    val amount: Money,
    val difference: Money,
    val late: Boolean,
    val reason: Text,
)

/**
 * Marks filings paid from the bank: core's [NavPaymentMatcher] pairs the TAX_PAYMENT debits with
 * the payment lines of approved or submitted filings. A filing is paid when every line has a debit;
 * the debit ids are kept in `filing_payment_match`. A different amount, a late payment or a payment
 * that fits nothing is an alert. Marking paid by hand ([FilingService.markPaid]) stays the fallback.
 */
@Service
class FilingPaymentService(
    private val repo: FilingRepository,
    private val paymentMatches: FilingPaymentMatchRepository,
    private val bank: BankTransactionService,
    private val alerts: AlertService,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
    private val figures: FilingFigures,
) {
    fun matches(filingId: FilingId): List<FilingPaymentMatch> = paymentMatches.ofFiling(filingId)

    fun matchPayments(): PaymentMatchSummary {
        val matchedLines = paymentMatches.matchedLines()
        val usedDebits = paymentMatches.usedDebits()
        val open = repo.list(null, includeSuperseded = false).filter { it.state in PAYABLE_STATES && it.paidAt == null }
        val byId = mutableMapOf<String, Pair<Filing, Payment>>()
        val obligations =
            open.flatMap { filing ->
                filing.payments.filter { it.taxType != null && (filing.id to it.taxType) !in matchedLines }.mapNotNull { payment ->
                    val due = filing.deadline ?: return@mapNotNull null
                    val id = "${filing.id}|${payment.taxType}"
                    byId[id] = filing to payment
                    payable(id, filing, payment, due)
                }
            }
        val debits =
            bank
                .bookedUntil(LocalDate.now(clock))
                .filter { it.category == BankCategory.TAX_PAYMENT && !it.isCredit && it.id !in usedDebits }
        val rowByKey = debits.associateBy { it.dedupeKey }
        val result = NavPaymentMatcher.match(debits.map { it.toClassification() }, obligations)

        var paidFilings = 0
        for (match in result.matches) {
            val (filing, payment) = byId.getValue(match.obligation.id)
            val row = rowByKey.getValue(match.payment.transaction.dedupeKey)
            tx.executeWithoutResult {
                paymentMatches.insert(
                    FilingPaymentMatch(
                        filing.id,
                        match.obligation.taxType,
                        row.id,
                        -row.amount,
                        match.difference,
                        match.late,
                        match.reason,
                    ),
                )
            }
            audit.record(
                "system",
                AuditAction.FILING_PAYMENT_MATCHED,
                "filing",
                filing.id,
                mapOf(
                    "payment" to payment.taxType,
                    "bankTransactionId" to row.id,
                    "difference" to match.difference.amount,
                ),
            )
            if (markPaidWhenComplete(filing)) paidFilings++
        }
        var raised = 0
        for (issue in result.issues) {
            val key = "nav-payment:${issue.code}:${contentKey(issue.message.toByteArray())}"
            if (alerts.raise(issue.code, Severity.WARNING, issue.asText(), key) != null) raised++
        }
        return PaymentMatchSummary(result.matches.size, paidFilings, raised)
    }

    /**
     * Core's matcher over every payment line of the current approved or submitted filings and every
     * tax debit up to [asOf], paid or not, for the monthly reconciliation (report check 7).
     */
    fun reconciliationResult(asOf: LocalDate): NavPaymentResult {
        val obligations =
            repo.list(null, includeSuperseded = false).filter { it.state in PAYABLE_STATES }.flatMap { filing ->
                filing.payments.filter { it.taxType != null }.mapNotNull { payment ->
                    filing.deadline?.let { payable("${filing.id}|${payment.label}", filing, payment, it) }
                }
            }
        val debits = bank.bookedUntil(asOf).filter { it.category == BankCategory.TAX_PAYMENT && !it.isCredit }
        return NavPaymentMatcher.match(debits.map { it.toClassification() }, obligations)
    }

    /** A payment line of [filing] as core's matcher sees it, named by the return and the line ("VAT return … : VAT"). */
    private fun payable(
        id: String,
        filing: Filing,
        payment: Payment,
        due: LocalDate,
    ) = PayableObligation(
        id,
        checkNotNull(payment.taxType) { "Only payment lines with a tax type are matched" },
        Forint.of(payment.amountHuf),
        due,
        Catalog.text("filing.payable", filing.labelParams("payment" to payment.label)),
    )

    /** Paid when every payment line with an amount has a matched debit; the paid amount is what the bank shows. */
    private fun markPaidWhenComplete(filing: Filing): Boolean {
        val matches = matches(filing.id)
        // A line without a tax type (stored before it existed) never matches, so such a filing is marked paid by hand.
        val lines =
            filing.payments
                .filter { it.amountHuf.signum() > 0 }
                .map { it.taxType }
                .toSet()
        if (lines.isEmpty() || !matches.map { it.taxType }.toSet().containsAll(lines)) return false
        val lastDebit = matches.maxOf { bank.get(it.bankTransactionId).bookedAt }
        if (!repo.markPaidIfUnpaid(
                filing.id,
                matches.map { it.amount }.sum(Forint.HUF),
                lastDebit.atZone(clock.zone).toInstant(),
            )
        ) {
            return false
        }
        audit.record(
            "system",
            AuditAction.FILING_PAID,
            "filing",
            filing.id,
            mapOf(
                "via" to "BANK_MATCH",
                "bankTransactionIds" to matches.map { it.bankTransactionId },
            ),
        )
        figures.changed(FilingFiguresChange.PAID)
        return true
    }

    companion object {
        private val PAYABLE_STATES = setOf(FilingState.APPROVED, FilingState.SUBMITTED, FilingState.ACCEPTED)
    }
}
