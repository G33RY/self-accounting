package hu.gergoimre.selfaccounting.app.platform.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** The identity and time every event gets from the clock (`DomainEvent.eventId`, `occurredAt`). */
data class EventStamp(
    val eventId: UUID,
    val occurredAt: Instant,
)

/**
 * The one way the app publishes domain events (docs/spring-platform-adoption.md §2.3). The
 * publication registry writes one row per listener in the publisher's transaction, and a module
 * listener only hears an event whose transaction committed, so publishing outside a transaction
 * would lose the event: that is refused.
 */
@Component
class DomainEvents(
    private val publisher: ApplicationEventPublisher,
    private val clock: Clock,
) {
    fun publish(event: (EventStamp) -> DomainEvent) {
        check(
            TransactionSynchronizationManager.isActualTransactionActive(),
        ) { "Domain events are published inside the change's transaction" }
        publisher.publishEvent(event(EventStamp(Ids.newId(clock), clock.instant())))
    }
}
