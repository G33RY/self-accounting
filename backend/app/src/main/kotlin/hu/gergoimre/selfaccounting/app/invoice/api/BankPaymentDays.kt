package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceClassifier
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate

/**
 * The payment day of an invoice that prints none, taken from the bank row that pays it (the bank
 * module calls this whenever its links change). The day decides the supply date of a prepayment and
 * of money paid before the supply (Áfa tv. 59. § (1), (3)). It never stands in for the payment due
 * date of a period: Áfa tv. 58. § (1a) takes the due date the parties agreed, whatever day the money
 * left (NAV guide "Időszakos elszámolású ügyletekre vonatkozó szabályozás változása", V.3).
 */
@Component
class BankPaymentDays(
    private val repo: Invoices,
    private val core: CoreInvoices,
    private val classifier: InvoiceClassifier,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    /**
     * Takes each invoice's payment day from [days] (null: no bank row pays it now). A day printed on
     * the invoice, reported by NAV or set by the owner always stands. An invoice whose supply date
     * moved with the day is sorted again; those are returned, so the caller can have the returns
     * and alerts follow.
     */
    fun take(days: Map<InvoiceId, LocalDate?>): List<InvoiceId> =
        repo.findAll(days.keys).filter { it.takes(days[it.id]) }.mapNotNull { invoice ->
            val id = invoice.id
            val day = days[id]
            val (before, after) = tx.execute { write(id, day) } ?: return@mapNotNull null
            audit.record(
                Actor.SYSTEM,
                AuditAction.INVOICE_PAID_DATE_FROM_BANK,
                "invoice",
                id,
                mapOf("changes" to mapOf(FIELD to mapOf("before" to before.paidDate, "after" to day))),
            )
            if (core.supplyDate(before) == core.supplyDate(after)) return@mapNotNull null
            classifier.classify(id)
            id
        }

    /** The invoice before and after [day] became its bank day; null when the day is not the bank's to set or is unchanged. */
    private fun write(
        id: InvoiceId,
        day: LocalDate?,
    ): Pair<Invoice, Invoice>? {
        val current = repo.find(id) ?: return null
        if (!current.takes(day)) return null
        val sources = if (day == null) current.fieldSources - FIELD else current.fieldSources + (FIELD to FieldSource.BANK)
        val updated = current.copy(paidDate = day, fieldSources = sources)
        repo.save(updated, withLines = false)
        return current to updated
    }

    /** True when [day] differs from the payment day and the day is the bank's: none yet, or the bank set it. */
    private fun Invoice.takes(day: LocalDate?): Boolean = paidDate != day && (paidDate == null || fieldSources[FIELD] == FieldSource.BANK)

    private companion object {
        const val FIELD = "paidDate"
    }
}
