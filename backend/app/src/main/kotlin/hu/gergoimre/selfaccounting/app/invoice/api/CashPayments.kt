package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.internal.CashPaymentRepository
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceChangeFollowUps
import hu.gergoimre.selfaccounting.app.partner.api.PartnerCashSettlements
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A cash payment the owner recorded for a sales invoice. */
@JvmInline
value class CashPaymentId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}

/** Money the owner received in cash for a sales invoice, in the invoice's currency. */
data class CashPayment(
    val id: CashPaymentId,
    val invoiceId: InvoiceId,
    val date: LocalDate,
    val amount: Money,
    val recordedBy: String,
)

/** The question a sales invoice asks when it has a paid date but no bank credit pays it. */
data class CashQuestion(
    val invoice: Invoice,
    val date: LocalDate,
    val amount: Money,
    val message: Text,
)

/** The owner's cash payments of sales invoices, as stored (revenue reads them). */
@Component
class CashPayments(
    private val payments: CashPaymentRepository,
) {
    fun all(): List<CashPayment> = payments.all()

    fun of(id: InvoiceId): List<CashPayment> = payments.of(id)
}

/** The invoice module's side of [PartnerCashSettlements]. */
@Component
class InvoiceCashSettlements(
    private val cash: CashPaymentService,
) : PartnerCashSettlements {
    override fun settledInCashOn(invoiceIds: Set<UUID>): Map<UUID, LocalDate> =
        cash.settledInCashOn(invoiceIds.map(::InvoiceId).toSet()).mapKeys { it.key.value }
}

/**
 * The owner's cash payments of sales invoices: recorded and removed by the owner, audited, and
 * followed at once by the returns (an approved or filed one gets a self-revision proposal).
 */
@Component
class CashPaymentService(
    private val invoices: Invoices,
    private val payments: CashPaymentRepository,
    private val coverage: InvoicePayments,
    private val followUps: InvoiceChangeFollowUps,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    fun of(id: InvoiceId): List<CashPayment> = payments.of(id)

    /** What pays [invoice]; null when nothing can be counted on it. */
    fun coverage(invoice: Invoice): InvoicePayment? = coverage.of(listOf(invoice))[invoice.id]

    private fun coverage(list: List<Invoice>): Map<InvoiceId, InvoicePayment> = if (list.isEmpty()) emptyMap() else coverage.of(list)

    /** Refused when [amount] is more than bank credits and cash left open on the invoice. */
    fun record(
        id: InvoiceId,
        date: LocalDate,
        amount: Money,
        beforeIssueConfirmed: Boolean,
        actor: String,
        ifMatch: IfMatch,
    ): InvoiceUpdate {
        val payment =
            checkNotNull(
                tx.execute {
                    val invoice = invoices.lock(id) ?: throw InvoiceError.NOT_FOUND.exception("id" to id)
                    ifMatch.check(invoice.version)
                    requireDay(invoice, date, beforeIssueConfirmed)
                    requireCountable(invoice, amount)
                    val payment = CashPayment(CashPaymentId(Ids.newId(clock)), id, date, amount, actor)
                    payments.insert(payment, actor)
                    invoices.saveAt(invoice, withLines = false)
                    payment
                },
            ) { "the cash payment transaction returned nothing" }
        audit.record(actor, AuditAction.INVOICE_CASH_PAYMENT_RECORDED, "invoice", id, details(payment))
        return InvoiceUpdate(checkNotNull(invoices.find(id)), followUps.afterChange(id, actor))
    }

    fun remove(
        id: InvoiceId,
        paymentId: CashPaymentId,
        actor: String,
        ifMatch: IfMatch,
    ): InvoiceUpdate {
        val payment =
            checkNotNull(
                tx.execute {
                    val invoice = invoices.lock(id) ?: throw InvoiceError.NOT_FOUND.exception("id" to id)
                    ifMatch.check(invoice.version)
                    val payment =
                        payments.of(id).firstOrNull { it.id == paymentId }
                            ?: throw InvoiceError.CASH_PAYMENT_NOT_FOUND.exception("id" to paymentId)
                    payments.delete(id, paymentId)
                    invoices.saveAt(invoice, withLines = false)
                    payment
                },
            ) { "the cash payment transaction returned nothing" }
        audit.record(actor, AuditAction.INVOICE_CASH_PAYMENT_REMOVED, "invoice", id, details(payment))
        return InvoiceUpdate(checkNotNull(invoices.find(id)), followUps.afterChange(id, actor))
    }

    /**
     * The question of [invoice]: a sale with a paid date nobody took from the bank, no cash recorded
     * and part of it still unpaid. Only asked: the owner's answer records the payment.
     */
    fun question(
        invoice: Invoice,
        coverage: InvoicePayment?,
        recorded: List<CashPayment>,
    ): CashQuestion? {
        // A paid date still to come asks nothing yet: its answer would be refused as a future cash day.
        val date = invoice.paidDate?.takeIf { !it.isAfter(LocalDate.now(clock)) }
        val open = coverage?.unpaid?.takeIf { it.isPositive }
        // A bank row in another currency leaves nothing to ask: what it paid is not the app's to convert.
        val byBank = coverage?.byBank ?: return null
        val asks =
            invoice.direction == InvoiceDirection.OUTBOUND &&
                invoice.status != InvoiceStatus.CANCELLED &&
                invoice.fieldSources[PAID_DATE] != FieldSource.BANK &&
                recorded.isEmpty()
        if (date == null || open == null || !asks) return null
        val message =
            if (byBank.isZero) {
                Catalog.text("invoice.cash.question", "date" to date)
            } else {
                Catalog.text("invoice.cash.questionRest", "date" to date, "open" to open.amount, "currency" to open.currency.code)
            }
        return CashQuestion(invoice, date, open, message)
    }

    /** The day of the last cash payment of each of [ids] that bank credits and cash together pay in full. */
    fun settledInCashOn(ids: Set<InvoiceId>): Map<InvoiceId, LocalDate> {
        val lastCash =
            payments
                .all()
                .filter { it.invoiceId in ids }
                .groupBy { it.invoiceId }
                .mapValues { (_, p) -> p.maxOf { it.date } }
        return coverage(invoices.findAll(lastCash.keys))
            .filterValues { it.status == InvoicePaymentStatus.PAID }
            .mapValues { (id, _) -> lastCash.getValue(id) }
    }

    /** Every sale that asks [question], for the Overview. */
    fun questions(): List<CashQuestion> {
        val candidates =
            invoices.active(InvoiceDirection.OUTBOUND).filter {
                it.paidDate != null && it.fieldSources[PAID_DATE] != FieldSource.BANK
            }
        if (candidates.isEmpty()) return emptyList()
        val withCash = payments.all().map { it.invoiceId }.toSet()
        val open = candidates.filter { it.id !in withCash }
        val covered = coverage(open)
        return open.mapNotNull { question(it, covered[it.id], emptyList()) }
    }

    /**
     * Cash is recorded once received, so never on a later day than today; a day before the invoice's
     * issue date (an advance payment) only once the owner confirmed it, since a mistyped year would
     * move the revenue into another tax year.
     */
    private fun requireDay(
        invoice: Invoice,
        date: LocalDate,
        beforeIssueConfirmed: Boolean,
    ) {
        if (date.isAfter(LocalDate.now(clock))) throw InvoiceError.CASH_DATE_FUTURE.exception("date" to date)
        val issue = invoice.issueDate
        if (issue != null && date.isBefore(issue) && !beforeIssueConfirmed) {
            throw InvoiceError.CASH_BEFORE_ISSUE.exception("date" to date, "issueDate" to issue)
        }
    }

    /** Refuses [amount] unless it is a positive sum in the currency of a sale that bank credits and cash leave at least that open. */
    private fun requireCountable(
        invoice: Invoice,
        amount: Money,
    ) {
        val open = coverage(invoice)?.unpaid
        val refusal =
            when {
                invoice.status == InvoiceStatus.CANCELLED -> {
                    InvoiceError.CANCELLED.exception("id" to invoice.id)
                }

                invoice.direction != InvoiceDirection.OUTBOUND -> {
                    InvoiceError.CASH_NOT_SALE.exception("id" to invoice.id)
                }

                !amount.isPositive -> {
                    InvoiceError.CASH_NOT_POSITIVE.exception("id" to invoice.id)
                }

                amount.currency.code != invoice.currency -> {
                    InvoiceError.CASH_CURRENCY.exception("currency" to invoice.currency)
                }

                open == null -> {
                    InvoiceError.CASH_NOT_COUNTABLE.exception("id" to invoice.id)
                }

                amount > open -> {
                    InvoiceError.CASH_ABOVE_OPEN.exception(
                        "open" to (if (open.isPositive) open.amount else 0).toString(),
                        "currency" to open.currency.code,
                    )
                }

                else -> {
                    null
                }
            }
        if (refusal != null) throw refusal
    }

    private fun details(payment: CashPayment) =
        mapOf(
            "cashDate" to payment.date.toString(),
            "cashAmount" to mapOf("amount" to payment.amount.amount.toPlainString(), "currency" to payment.amount.currency.code),
        )

    private companion object {
        const val PAID_DATE = "paidDate"
    }
}
