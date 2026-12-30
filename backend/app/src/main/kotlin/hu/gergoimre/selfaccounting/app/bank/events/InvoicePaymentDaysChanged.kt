package hu.gergoimre.selfaccounting.app.bank.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import java.time.Instant
import java.util.UUID

/** A bank row started or stopped paying [invoiceIds], which moved their supply dates; the returns follow. */
data class InvoicePaymentDaysChanged(
    val invoiceIds: List<InvoiceId>,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
