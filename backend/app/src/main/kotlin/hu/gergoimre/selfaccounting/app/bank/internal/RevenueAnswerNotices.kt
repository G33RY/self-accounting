package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.CreditPaymentState
import hu.gergoimre.selfaccounting.app.bank.api.CreditPayments
import hu.gergoimre.selfaccounting.app.bank.events.BankCategoryAnswered
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * After the owner calls a credit revenue, wherever they answered, they hear whether it pays a sale
 * (which one) or still needs linking, and how to link it: the answer itself links nothing.
 */
@Component
class RevenueAnswerNotices(
    private val transactions: BankTransactionService,
    private val payments: CreditPayments,
    private val notifications: NotificationService,
    private val messages: Messages,
) {
    @ApplicationModuleListener
    fun onAnswered(event: BankCategoryAnswered) {
        if (event.category != BankCategory.REVENUE) return
        val row = transactions.get(event.transactionId)
        val payment = payments.of(row.id)
        val credit =
            listOf(
                "amount" to row.amount,
                "currency" to row.amount.currency.code,
                "date" to row.bookedAt.toLocalDate(),
                "partner" to (row.counterparty ?: row.description),
            )
        val text =
            when (payment.state) {
                CreditPaymentState.PAYS_INVOICES -> {
                    val invoices =
                        payment.invoices.joinToString { i ->
                            listOfNotNull(i.invoiceNumber ?: "–", i.partnerName?.let { "($it)" }).joinToString(" ")
                        }
                    messages.forOwner(
                        "bank.revenueCredit.paysInvoices",
                        credit + listOf("count" to payment.invoices.size, "invoices" to invoices),
                    )
                }

                CreditPaymentState.NOT_LINKED -> {
                    messages.forOwner("bank.revenueCredit.notLinked", credit)
                }

                CreditPaymentState.AWAITS_ANSWER, CreditPaymentState.NOT_REVENUE -> {
                    // Another answer has taken its place meanwhile: that one is told on its own.
                    return
                }
            }
        notifications.notify("revenue-credit:${row.id}:${event.eventId}", text)
    }
}
