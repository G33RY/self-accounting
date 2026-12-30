package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Payment
import hu.gergoimre.selfaccounting.app.filing.api.PaymentSignal
import hu.gergoimre.selfaccounting.app.filing.api.PaymentSignalStatus
import hu.gergoimre.selfaccounting.app.filing.internal.FilingPaymentMatchRepository
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.matching.NavPaymentMatcher
import hu.gergoimre.selfaccounting.core.matching.PayableObligation
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate

/**
 * Core's matcher over the payment lines of every EXTERNAL filing (so a payment for a period before
 * the window is not taken for one in it) and the tax debits not already matched to an app filing.
 * The accountant pays by the deadline, so a debit is attributed only within [PAYMENT_WINDOW_DAYS]
 * of a due date: wider, the monthly VAT periods overlap and nothing could be attributed.
 */
@Component
class ShadowPayments(
    private val filings: FilingRepository,
    private val paymentMatches: FilingPaymentMatchRepository,
    private val bank: BankTransactionService,
    private val clock: Clock,
) {
    fun signals(): Map<FilingId, List<PaymentSignal>> {
        val today = LocalDate.now(clock)
        val external =
            filings
                .list(null, includeSuperseded = false)
                .filter { it.state == FilingState.EXTERNAL }
                .mapNotNull { f -> f.deadline?.let { f to it } }
        val obligations =
            external.flatMap { (f, deadline) ->
                taxLines(f).map { (taxType, line) ->
                    PayableObligation(
                        "${f.id}|$taxType",
                        taxType,
                        Forint.of(line.amountHuf).toWholeForint(),
                        deadline,
                        Catalog.text("filing.payable", f.labelParams("payment" to line.label)),
                    )
                }
            }
        if (obligations.isEmpty()) return emptyMap()
        val used = paymentMatches.usedDebits()
        val debits = bank.bookedUntil(today).filter { it.category == BankCategory.TAX_PAYMENT && !it.isCredit && it.id !in used }
        val byKey = debits.associateBy { it.dedupeKey }
        val matches =
            NavPaymentMatcher
                .match(debits.map { it.toClassification() }, obligations, PAYMENT_WINDOW_DAYS)
                .matches
                .associateBy { it.obligation.id }
        return external.associate { (f, deadline) ->
            f.id to
                taxLines(f).map { (taxType, line) ->
                    val match = matches["${f.id}|$taxType"]
                    val debit = match?.let { byKey.getValue(it.payment.transaction.dedupeKey) }
                    val status =
                        when {
                            match == null && today.isAfter(deadline) -> PaymentSignalStatus.NOT_FOUND
                            match == null -> PaymentSignalStatus.NOT_DUE
                            match.difference.isZero -> PaymentSignalStatus.MATCH
                            else -> PaymentSignalStatus.DIFFERENCE
                        }
                    PaymentSignal(
                        taxType,
                        match?.obligation?.amount ?: Forint.of(line.amountHuf).toWholeForint(),
                        debit?.amount?.unaryMinus(),
                        debit?.id,
                        debit?.bookedAt?.toLocalDate(),
                        deadline,
                        status,
                    )
                }
        }
    }

    /** The filing's payment lines of a tax with something to pay, by their tax. */
    private fun taxLines(f: Filing): List<Pair<TaxType, Payment>> =
        f.payments.mapNotNull { line -> line.taxType?.takeIf { line.amountHuf.signum() > 0 }?.let { it to line } }

    private companion object {
        const val PAYMENT_WINDOW_DAYS = 20L
    }
}
