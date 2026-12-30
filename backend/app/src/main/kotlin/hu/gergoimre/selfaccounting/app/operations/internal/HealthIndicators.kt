package hu.gergoimre.selfaccounting.app.operations.internal

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.events.EventPublications
import hu.gergoimre.selfaccounting.app.platform.jobs.JobJournal
import hu.gergoimre.selfaccounting.app.platform.jobs.JobState
import hu.gergoimre.selfaccounting.app.telegram.api.TelegramPoller
import org.springframework.boot.health.contributor.AbstractHealthIndicator
import org.springframework.boot.health.contributor.Health
import org.springframework.stereotype.Component
import java.time.Instant

/** The Telegram poller (approval buttons): whether it runs here and has polled recently. */
data class TelegramHealth(
    val enabled: Boolean,
    val alive: Boolean,
    val lastPollAt: Instant?,
)

/** Background work that needs the owner: jobs that gave up, missed runs nothing has covered, undelivered events. */
data class JobsHealth(
    val gaveUp: List<String>,
    val missed: List<String>,
    val undeliveredEvents: Int,
)

/*
 * The two indicators report details but never turn the aggregate DOWN (docs/spring-platform-adoption.md
 * §4.8): a stopped poller or a failed NAV sync is the owner's to fix, and a DOWN container would only
 * be restarted. The database indicator is actuator's own.
 */

@Component("telegramPolling")
class TelegramPollingHealth(
    private val poller: TelegramPoller,
    private val props: AppProperties,
) : AbstractHealthIndicator() {
    fun snapshot(): TelegramHealth = TelegramHealth(props.telegram.enabled && props.scheduling.enabled, poller.alive, poller.lastPollAt)

    override fun doHealthCheck(builder: Health.Builder) {
        val telegram = snapshot()
        builder
            .up()
            .withDetail("enabled", telegram.enabled)
            .withDetail("alive", telegram.alive)
            .withDetail("lastPollAt", telegram.lastPollAt.toString())
    }
}

@Component("jobs")
class JobsHealthIndicator(
    private val journal: JobJournal,
    private val events: EventPublications,
) : AbstractHealthIndicator() {
    fun snapshot(): JobsHealth {
        val jobs = journal.jobs()
        return JobsHealth(
            gaveUp = jobs.filter { it.state == JobState.GAVE_UP }.map { it.name },
            missed = jobs.filter { it.missedRunAt != null }.map { it.name },
            undeliveredEvents = events.undeliveredCount(),
        )
    }

    // A query that fails makes this indicator DOWN (AbstractHealthIndicator): the database is down then too.
    override fun doHealthCheck(builder: Health.Builder) {
        val attention = snapshot()
        builder
            .up()
            .withDetail("gaveUp", attention.gaveUp)
            .withDetail("missed", attention.missed)
            .withDetail("undeliveredEvents", attention.undeliveredEvents)
    }
}
