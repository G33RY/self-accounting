package hu.gergoimre.selfaccounting.app.filing.events

import hu.gergoimre.platform.core.event.DomainEvent
import java.time.Instant
import java.util.UUID

/**
 * What the returns owe or what is paid on them changed: a new version, a payment, a return filed (by
 * hand or through eÁFA), or the HIPA advance paid. The tax reserve and the deadline reminders follow it.
 */
data class FilingFiguresChanged(
    val change: FilingFiguresChange,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent

enum class FilingFiguresChange { NEW_VERSION, PAID, SUBMITTED, HIPA_ADVANCE, CAPITAL_ASSET_ADJUSTMENT }
