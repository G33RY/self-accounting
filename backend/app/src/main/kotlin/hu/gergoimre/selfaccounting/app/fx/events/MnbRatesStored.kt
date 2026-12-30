package hu.gergoimre.selfaccounting.app.fx.events

import hu.gergoimre.platform.core.event.DomainEvent
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** MNB rates for [from]..[to] were stored; whatever was converted without them can be converted now. */
data class MnbRatesStored(
    val from: LocalDate,
    val to: LocalDate,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
