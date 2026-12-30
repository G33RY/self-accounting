package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.MatchingPayment
import hu.gergoimre.selfaccounting.app.invoice.api.MatchingPayments
import org.springframework.stereotype.Component

/** The invoice checks' view of the bank rows. */
@Component
class BankMatchingPayments(
    private val transactions: BankTransactionRepository,
    private val invoices: Invoices,
) : MatchingPayments {
    /**
     * The row [InvoicePaymentAssignment] gives the invoice. Only invoices and rows of the same amount
     * and currency compete for a row, so only those are read; [invoice] is taken as given (it may
     * carry changes not saved yet).
     */
    override fun find(invoice: Invoice): MatchingPayment? {
        val payment = InvoicePaymentAssignment.paymentOf(invoice) ?: return null
        val rivals =
            invoices.active(invoice.direction).filter { other ->
                other.id != invoice.id &&
                    InvoicePaymentAssignment.paymentOf(other)?.let {
                        it.amount.compareTo(payment.amount) == 0 && it.currency == payment.currency
                    } == true
            }
        val rows = transactions.paymentCandidates(credit = payment.amount.signum() > 0, signedAmount = payment.amount)
        val row = InvoicePaymentAssignment.assign(rivals + invoice, rows)[invoice.id] ?: return null
        return MatchingPayment(row.id.value, row.bookedAt.toLocalDate(), row.amount.amount.abs(), row.amount.currency.code)
    }
}
