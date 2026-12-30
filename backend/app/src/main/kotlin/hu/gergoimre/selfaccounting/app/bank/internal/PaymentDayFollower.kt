package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.bank.events.InvoicePaymentDaysChanged
import hu.gergoimre.selfaccounting.app.invoice.api.BankPaymentDays
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * Gives a purchase invoice the booking day of the bank row paying it as its payment day, unless the
 * invoice has its own ([BankPaymentDays]); the returns follow the invoices whose supply date moved
 * ([InvoicePaymentDaysChanged]).
 */
@Component
class PaymentDayFollower(
    private val payments: BankPartnerRepository,
    private val paymentDays: BankPaymentDays,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
) {
    /** Follows [invoiceIds], whose paying rows may have changed. */
    fun follow(invoiceIds: Set<InvoiceId>) {
        if (invoiceIds.isEmpty()) return
        val paidOn = payments.paidOn(invoiceIds.map { it.value }.toSet())
        val moved = paymentDays.take(invoiceIds.associateWith { paidOn[it.value] })
        if (moved.isEmpty()) return
        tx.executeWithoutResult { events.publish { stamp -> InvoicePaymentDaysChanged(moved, stamp.eventId, stamp.occurredAt) } }
    }

    /** Follows every invoice a bank row pays, e.g. after the invoices may have changed. */
    fun followAll() = follow(payments.paidInvoices())
}
