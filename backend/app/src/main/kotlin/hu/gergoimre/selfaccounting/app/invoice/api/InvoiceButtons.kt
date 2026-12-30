package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.app.inbox.api.ButtonAction

/** The button actions on invoice messages; the Telegram handler routes them back to [InvoiceService]. */
object InvoiceButtons {
    /** "The data is correct" on an invoice's one-tap review. */
    const val CONFIRM = "i"

    fun confirm(invoiceId: InvoiceId) = ButtonAction(CONFIRM, invoiceId.value)
}
