package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.core.Text
import org.springframework.scheduling.support.CronExpression
import java.time.Duration
import java.time.Instant

/**
 * A unit of background work (docs/spring-platform-adoption.md §5.2). Each module declares its jobs
 * as beans; [JobDispatcher] finds them by type. A job must be safe to run twice and after a partial
 * run: a run that timed out or was abandoned may have done part of its work.
 */
interface ScheduledJob {
    /** Stable: the journal and the frontend's job labels key on it. */
    val name: String
    val schedule: Schedule
    val timeout: Duration

    /** The run-level retry; [RetryPolicy.NONE] for sweeps, whose items retry on their own. */
    val retry: RetryPolicy

    /** How late a missed cron fire may still run (once, as a catch-up). */
    val catchUp: Duration get() = DEFAULT_CATCH_UP

    fun run(context: JobContext): JobOutcome
}

/** A missed fire is caught up within a day unless the job says otherwise. */
val DEFAULT_CATCH_UP: Duration = Duration.ofHours(24)

sealed interface Schedule {
    /** A Spring cron expression (seconds first), in the clock's zone. */
    data class Cron(
        val expression: String,
    ) : Schedule {
        val parsed: CronExpression = CronExpression.parse(expression)
    }

    /** A sweep: due when its last start is [interval] ago. An idle sweep writes no journal row. */
    data class Every(
        val interval: Duration,
    ) : Schedule

    /** Runs only when requested ([JobRequests]). */
    data object OnRequest : Schedule
}

enum class JobTrigger { SCHEDULED, CATCH_UP, RETRY, REQUESTED, MANUAL, STARTUP }

data class JobContext(
    val runId: JobRunId,
    val trigger: JobTrigger,
    /** 1 for a fresh run; n for the n-th attempt after failures. */
    val attempt: Int,
    /** The cron fire this run is for, when it is a scheduled or caught-up one. */
    val scheduledFor: Instant?,
    /** Why the job was requested, oldest first; empty when nobody asked. */
    val causes: List<Text>,
)

sealed interface JobOutcome {
    /** [result] is what the run did, a catalog text (`job.result.*`) with its counts as parameters, never program output. */
    data class Done(
        val result: Text,
    ) : JobOutcome

    /** Nothing to do (e.g. a sweep that found no work, MNB rates on a public holiday). */
    data object Idle : JobOutcome
}

/**
 * Thrown by a job body that did part of its work and failed the rest (a sweep whose items failed):
 * the run is FAILED, as for any other exception, and [result] says what it did and what failed, in
 * the catalog's words (`job.result.*`).
 *
 * With [retry] false the failure is final: trying again cannot change it (NAV refused the login the
 * owner asked to test), and [result] already tells the owner what to do. The run is FAILED, but it
 * is not retried, raises no alert and leaves the job ready for the next request.
 */
class JobRunFailed(
    val result: Text,
    val retry: Boolean = true,
) : RuntimeException(result.english)

/** Where a job stands, as the dashboard shows it. */
enum class JobState { IDLE, RUNNING, RETRY_PENDING, GAVE_UP }

/** The journal's outcome of a run; MISSED is a cron fire that did not run on time. */
enum class RunOutcome { RUNNING, SUCCEEDED, IDLE, FAILED, TIMED_OUT, ABANDONED, MISSED }

/** A job declared by its parts, for the modules' job beans. */
class Job(
    override val name: String,
    override val schedule: Schedule,
    override val timeout: Duration,
    override val retry: RetryPolicy,
    override val catchUp: Duration = DEFAULT_CATCH_UP,
    private val body: (JobContext) -> JobOutcome,
) : ScheduledJob {
    override fun run(context: JobContext): JobOutcome = body(context)

    override fun toString(): String = "Job($name)"
}
