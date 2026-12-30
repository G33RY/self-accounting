package hu.gergoimre.selfaccounting.app.dashboard.internal

import hu.gergoimre.selfaccounting.app.invoice.api.CashPaymentService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import org.springframework.stereotype.Component

/** What the Overview says about invoices: how many wait for a check, and the sales marked paid that no bank credit covers. */
@Component
class DashboardInvoices(
    private val invoices: InvoiceService,
    private val cash: CashPaymentService,
    private val messages: Messages,
) {
    fun countToCheck(): Int = invoices.countToCheck()

    fun countAiRead(): Int = invoices.countByVerification(Verification.AI_UNVERIFIED)

    /** Each with its question in the request's language. */
    fun paidWithoutBankCredit(): List<PaidWithoutBankCredit> =
        cash.questions().map {
            PaidWithoutBankCredit(it.invoice.id.value, it.invoice.invoiceNumber, messages.forRequest(it.message))
        }
}
