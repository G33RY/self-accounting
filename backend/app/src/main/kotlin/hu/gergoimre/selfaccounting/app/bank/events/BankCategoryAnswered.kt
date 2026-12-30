package hu.gergoimre.selfaccounting.app.bank.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import java.time.Instant
import java.util.UUID

/** The owner's answer to the row's category question is applied: the row and its sender's other open rows have [category]. */
data class BankCategoryAnswered(
    val transactionId: BankTransactionId,
    val category: BankCategory,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
