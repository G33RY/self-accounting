package hu.gergoimre.selfaccounting.app.invoice.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import java.time.Instant
import java.util.UUID

/**
 * One batch of the NAV remap corrected the line VAT of [invoiceIds] from their stored NAV XML: the
 * returns that hold them are computed again, once for the batch.
 */
data class NavInvoicesRemapped(
    val invoiceIds: List<InvoiceId>,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
