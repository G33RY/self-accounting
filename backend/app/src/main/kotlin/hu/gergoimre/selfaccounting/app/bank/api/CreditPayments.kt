package hu.gergoimre.selfaccounting.app.bank.api

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import org.springframework.stereotype.Service

/**
 * The sales a credit pays today, as the returns count them: the owner's link, or the app's own
 * match of a credit nobody linked. The filing module implements it, since revenue counting is its rule.
 */
fun interface CreditInvoices {
    /** The invoices [credit] pays; null when it does not count as revenue. */
    fun paidBy(credit: StoredBankTransaction): List<InvoiceId>?
}

/** Where a credit stands as revenue. */
enum class CreditPaymentState {
    /** A question about the row waits for the owner: whether it is revenue is not known yet. */
    AWAITS_ANSWER,

    /** Not money in, or the owner said it is not revenue. */
    NOT_REVENUE,

    /** Revenue that pays [CreditPayment.invoices]. */
    PAYS_INVOICES,

    /** Revenue no invoice is linked to or matched with yet. */
    NOT_LINKED,
}

data class CreditPaidInvoice(
    val id: InvoiceId,
    val invoiceNumber: String?,
    /** The customer the invoice names. */
    val partnerName: String?,
    /** The owner linked the row to it; otherwise the app matched it. */
    val linkedByOwner: Boolean,
)

data class CreditPayment(
    val state: CreditPaymentState,
    val invoices: List<CreditPaidInvoice>,
)

/** Whether a bank credit pays a sale, for telling the owner after they called it revenue. */
@Service
class CreditPayments(
    private val transactions: BankTransactionService,
    private val creditInvoices: CreditInvoices,
    private val invoices: Invoices,
) {
    fun of(id: BankTransactionId): CreditPayment {
        val row = transactions.get(id)
        if (row.awaitsOwner) return CreditPayment(CreditPaymentState.AWAITS_ANSWER, emptyList())
        val paid =
            creditInvoices.paidBy(row)
                ?: return CreditPayment(CreditPaymentState.NOT_REVENUE, emptyList())
        if (paid.isEmpty()) return CreditPayment(CreditPaymentState.NOT_LINKED, emptyList())
        return CreditPayment(
            CreditPaymentState.PAYS_INVOICES,
            paid.mapNotNull { invoiceId ->
                invoices.find(invoiceId)?.let { CreditPaidInvoice(it.id, it.invoiceNumber, it.customerName, row.invoiceId == it.id) }
            },
        )
    }
}
