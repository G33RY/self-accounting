package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant

/** A declared job and where it stands. */
data class JobStatus(
    val name: String,
    val schedule: Schedule,
    val state: JobState,
    /** The outcome of the latest finished run. */
    val lastOutcome: RunOutcome?,
    val lastSuccessAt: Instant?,
    /** When a sweep last looked for work, found or not. */
    val lastCheckedAt: Instant?,
    /** The next scheduled run; null for a job that runs on request or has no state yet. */
    val nextFireAt: Instant?,
    /** When a failed job tries again (state RETRY_PENDING). */
    val nextAttemptAt: Instant?,
    /** The fire time of a missed run that no later run has covered yet. */
    val missedRunAt: Instant?,
)

/** What the jobs and their journal (`job_run`) show to the owner: read only. */
@Service
class JobJournal(
    private val runner: JobRunner,
    private val states: ScheduledJobRepository,
    private val runs: JobRunRepository,
    private val clock: Clock,
) {
    /** Every declared job by name. */
    fun jobs(): List<JobStatus> {
        val rows = states.all().associateBy { it.name }
        return runner.jobs.sortedBy { it.name }.map { job ->
            val row = rows[job.name]
            val schedule = job.schedule
            JobStatus(
                name = job.name,
                schedule = schedule,
                state = row?.state ?: JobState.IDLE,
                lastOutcome = runs.lastFinished(job.name)?.outcome,
                lastSuccessAt = row?.lastSuccessAt,
                lastCheckedAt = row?.lastCheckedAt,
                nextFireAt =
                    row?.let {
                        when (schedule) {
                            is Schedule.Cron -> schedule.parsed.next(it.lastFireAt.atZone(clock.zone))?.toInstant()
                            is Schedule.Every -> it.lastFireAt.plus(schedule.interval)
                            Schedule.OnRequest -> null
                        }
                    },
                nextAttemptAt = row?.nextAttemptAt,
                missedRunAt = runs.openMissed(job.name)?.scheduledFor,
            )
        }
    }

    /** The journal, newest first. */
    fun page(
        cursor: String?,
        size: Int,
    ): PageResponse<JobRun> = runs.page(cursor, size)

    /** Each job's latest run, newest first: one row per job that has run. */
    fun latestRuns(): List<JobRun> =
        runner.jobs
            .mapNotNull { runs.latest(it.name) }
            .sortedWith(compareByDescending<JobRun> { it.startedAt }.thenByDescending { it.id.value })

    fun get(id: JobRunId): JobRun? = runs.get(id)
}
