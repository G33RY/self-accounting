package hu.gergoimre.selfaccounting.app.profile.events

import hu.gergoimre.platform.core.event.DomainEvent
import java.time.Instant
import java.util.UUID

/** A new profile version was saved; every return computed from the profile is due again. */
data class ProfileChanged(
    val profileVersion: Int,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
