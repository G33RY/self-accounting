package hu.gergoimre.selfaccounting.app.platform.events

import hu.gergoimre.selfaccounting.app.platform.alerts.OperationalAlerts
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.EVENT_PUBLICATION
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.modulith.events.CompletedEventPublications
import org.springframework.modulith.events.EventPublication
import org.springframework.modulith.events.FailedEventPublications
import org.springframework.modulith.events.ResubmissionOptions
import org.springframework.modulith.events.core.EventPublicationRegistry
import org.springframework.modulith.events.core.Staleness
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Keeps the event publication registry moving (docs/spring-platform-adoption.md §2.3): a listener
 * that failed, or whose process died, is delivered again; one that keeps failing for an hour is
 * alerted instead of being retried unseen; completed publications are kept 30 days. A listener that
 * throws leaves its publication FAILED; one still PUBLISHED or PROCESSING after [RESUBMIT_AFTER]
 * belonged to a process that died (listeners are cheap, §2.3) and is marked FAILED first.
 */
@Component
class EventPublications(
    private val registry: EventPublicationRegistry,
    private val failed: FailedEventPublications,
    private val completed: CompletedEventPublications,
    private val dsl: DSLContext,
    private val alerts: OperationalAlerts,
    private val clock: Clock,
) {
    /** Resubmits what has been undelivered for more than [RESUBMIT_AFTER]; returns how many publications were due. */
    fun resubmitDue(): Int {
        val due = countIncompleteOlderThan(RESUBMIT_AFTER)
        if (due > 0) resubmitOlderThan(RESUBMIT_AFTER)
        alertUndelivered()
        return due
    }

    /** At start: whatever the previous process left undelivered, whatever its age. */
    fun resubmitOutstanding() {
        resubmitOlderThan(Duration.ZERO)
    }

    private fun resubmitOlderThan(age: Duration) {
        registry.markStalePublicationsFailed(OlderThan(age))
        failed.resubmit(ResubmissionOptions.defaults().withMinAge(age))
    }

    /** Any publication not yet completed is stale once it is older than [age]. */
    private class OlderThan(
        private val age: Duration,
    ) : Staleness {
        // Staleness reads a zero duration as "not monitored"; a nanosecond is "anything published before now".
        override fun getStaleness(status: EventPublication.Status): Duration = maxOf(age, Duration.ofNanos(1))
    }

    /** Publications still undelivered after [UNDELIVERED_ALERT_AFTER], the ones alerted as EVENT_UNDELIVERED. */
    fun undeliveredCount(): Int = countIncompleteOlderThan(UNDELIVERED_ALERT_AFTER)

    fun pruneCompleted() {
        completed.deletePublicationsOlderThan(KEEP_COMPLETED)
    }

    private fun countIncompleteOlderThan(age: Duration): Int =
        dsl.fetchCount(
            EVENT_PUBLICATION,
            EVENT_PUBLICATION.COMPLETION_DATE.isNull.and(EVENT_PUBLICATION.PUBLICATION_DATE.lt(clock.instant().minus(age).utc())),
        )

    private fun alertUndelivered() {
        val oldest = DSL.min(EVENT_PUBLICATION.PUBLICATION_DATE)
        dsl
            .select(EVENT_PUBLICATION.LISTENER_ID, oldest)
            .from(EVENT_PUBLICATION)
            .where(EVENT_PUBLICATION.COMPLETION_DATE.isNull)
            .and(EVENT_PUBLICATION.PUBLICATION_DATE.le(clock.instant().minus(UNDELIVERED_ALERT_AFTER).utc()))
            .groupBy(EVENT_PUBLICATION.LISTENER_ID)
            .forEach { row ->
                val listener = row.value1()!!
                alerts.warn(
                    code = "EVENT_UNDELIVERED",
                    text =
                        Catalog.text(
                            "alert.EVENT_UNDELIVERED",
                            "listener" to listener,
                            "since" to
                                row
                                    .value2()!!
                                    .atZoneSameInstant(clock.zone)
                                    .toLocalDateTime()
                                    .truncatedTo(ChronoUnit.MINUTES),
                        ),
                    dedupeKey = "event-undelivered:$listener:${LocalDate.now(clock)}",
                )
            }
    }

    companion object {
        val RESUBMIT_AFTER: Duration = Duration.ofMinutes(5)
        val UNDELIVERED_ALERT_AFTER: Duration = Duration.ofHours(1)
        val KEEP_COMPLETED: Duration = Duration.ofDays(30)
    }
}
