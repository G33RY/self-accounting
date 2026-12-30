package hu.gergoimre.selfaccounting.app.invoice.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import java.time.Instant
import java.util.UUID

/**
 * Sorting the invoice again changed its classification or what it waits for (a VAT treatment, its
 * supply date): what the owner is told about waiting items follows. [waits]: the invoice still
 * waits for an answer of the owner's.
 */
data class InvoiceClassificationChanged(
    val invoiceId: InvoiceId,
    val waits: Boolean,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
