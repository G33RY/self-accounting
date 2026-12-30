package hu.gergoimre.selfaccounting.app.bank.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.bank.api.BankImportId
import java.time.Instant
import java.util.UUID

/** A statement added transactions, already classified; tax debits among them may pay filings. */
data class BankTransactionsImported(
    val importId: BankImportId,
    val added: Int,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
