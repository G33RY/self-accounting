package hu.gergoimre.selfaccounting.app.bank.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import java.time.Instant
import java.util.UUID

/** The owner gave a bank row its category by hand; [incoming] for money in. */
data class BankTransactionCategorised(
    val transactionId: BankTransactionId,
    val incoming: Boolean,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
