package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime

/**
 * Decides which jobs are due and hands them to [JobRunner] (docs/spring-platform-adoption.md §5.2).
 * A tick only reads and claims; the runs go on on the task executor. Tests drive time with a
 * MutableClock and call [tick] themselves.
 */
@Component
class JobDispatcher(
    private val runner: JobRunner,
    private val states: ScheduledJobRepository,
    private val props: AppProperties,
    private val clock: Clock,
) {
    /** One pass: expired claims first, then every due job. Returns the runs it started. */
    fun tick(): List<JobExecution> {
        expireClaims()
        val now = clock.instant()
        val rows = states.all().associateBy { it.name }
        return runner.jobs.mapNotNull { job -> rows[job.name]?.let { dispatch(job, it, now) } }
    }

    /** Claims past their time: stuck runs are alerted, runs that died with a process are abandoned (also at boot). */
    fun expireClaims() {
        val now = clock.instant()
        runner.jobs.forEach { states.ensure(it.name, now) }
        states
            .all()
            .filter { it.state == JobState.RUNNING && it.claimedUntil?.isBefore(now) == true }
            .forEach(runner::expireClaim)
    }

    private fun dispatch(
        job: ScheduledJob,
        state: JobStateRow,
        now: Instant,
    ): JobExecution? {
        if (state.state == JobState.RUNNING) return null
        when (val schedule = job.schedule) {
            is Schedule.Cron -> {
                val fire = latestFire(schedule, state.lastFireAt, now)
                if (fire != null) {
                    val late = Duration.between(fire, now) > props.jobs.missedGrace
                    return when {
                        !late -> {
                            runner.launch(job, JobTrigger.SCHEDULED, scheduledFor = fire, fireAt = fire)
                        }

                        Duration.between(fire, now) <= job.catchUp -> {
                            runner.launch(job, JobTrigger.CATCH_UP, scheduledFor = fire, fireAt = fire, missedFire = fire)
                        }

                        else -> {
                            runner.skipMissed(job, fire)
                            otherwiseDue(job, state, now)
                        }
                    }
                }
            }

            is Schedule.Every -> {
                if (!state.lastFireAt.plus(schedule.interval).isAfter(now)) {
                    return runner.launch(job, JobTrigger.SCHEDULED, fireAt = now)
                }
            }

            Schedule.OnRequest -> {
                // Runs only through a request or a retry.
            }
        }
        return otherwiseDue(job, state, now)
    }

    /** Due by a pending retry, else by a request. */
    private fun otherwiseDue(
        job: ScheduledJob,
        state: JobStateRow,
        now: Instant,
    ): JobExecution? =
        when {
            state.state == JobState.RETRY_PENDING && state.nextAttemptAt?.isAfter(now) == false -> runner.launch(job, JobTrigger.RETRY)
            state.requestedAt != null -> runner.launch(job, JobTrigger.REQUESTED)
            else -> null
        }

    /**
     * The latest fire time after [lastFire] and not after [now], in the clock's zone (Budapest, DST
     * included); only that one is run or caught up, since jobs work from state.
     */
    private fun latestFire(
        schedule: Schedule.Cron,
        lastFire: Instant,
        now: Instant,
    ): Instant? {
        val end = now.atZone(clock.zone)
        var latest: ZonedDateTime? = null
        var next = schedule.parsed.next(lastFire.atZone(clock.zone))
        var steps = 0
        while (next != null && !next.isAfter(end) && steps++ < MAX_FIRES_SCANNED) {
            latest = next
            next = schedule.parsed.next(next)
        }
        return latest?.toInstant()
    }

    private companion object {
        /** More than a year of minutely fires: a bound on the scan after a long downtime. */
        const val MAX_FIRES_SCANNED = 600_000
    }
}
