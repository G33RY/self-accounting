package hu.gergoimre.selfaccounting.app.invoice.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import java.time.Instant
import java.util.UUID

/** The invoice is with another partner now ([to] null: nobody); the bank rows paying it follow. */
data class InvoicePartnerChanged(
    val invoiceId: InvoiceId,
    val from: PartnerId?,
    val to: PartnerId?,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
