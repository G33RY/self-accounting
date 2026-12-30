package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceError
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.exception

/** The stored invoice [id]; NOT_FOUND when there is none. */
fun Invoices.existing(id: InvoiceId): Invoice = find(id) ?: throw InvoiceError.NOT_FOUND.exception("id" to id)

/** [Invoices.lock]: the stored invoice [id], locked until the caller's transaction ends; NOT_FOUND when there is none. */
fun Invoices.lockedExisting(id: InvoiceId): Invoice = lock(id) ?: throw InvoiceError.NOT_FOUND.exception("id" to id)
