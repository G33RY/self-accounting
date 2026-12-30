package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.alerts.OperationalAlerts
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Text
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.AsyncTaskExecutor
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A started run; [await] blocks until it has finished and its claim is released (tests, start-up runs). */
class JobExecution(
    val runId: JobRunId,
    private val finished: CompletableFuture<RunOutcome>,
) {
    fun await(): RunOutcome = finished.join()
}

/**
 * Claims a job, runs its body under its timeout on Boot's task executor, journals the run and
 * applies its retry policy (docs/spring-platform-adoption.md §5.2). The claim on `scheduled_job` is
 * what keeps two runs of one job apart, whatever started them; it is released only once the body
 * has really returned, so a body that ignores its interrupt never overlaps its own retry.
 */
@Component
class JobRunner(
    // Resolved on first use: jobs reach services that request runs, which need this runner.
    declaredJobs: ObjectProvider<ScheduledJob>,
    private val states: ScheduledJobRepository,
    private val runs: JobRunRepository,
    private val policies: RetryPolicies,
    private val alerts: OperationalAlerts,
    private val tx: TransactionTemplate,
    @param:Qualifier("applicationTaskExecutor") private val executor: AsyncTaskExecutor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val byName: Map<String, ScheduledJob> by lazy {
        val jobs = declaredJobs.orderedStream().toList()
        jobs.associateBy { it.name }.also { byName ->
            require(byName.size == jobs.size) { "Job names must be unique: ${jobs.groupBy { it.name }.filterValues { it.size > 1 }.keys}" }
        }
    }

    /** Runs this process is executing, by run id: a claim past its time is stuck if listed, abandoned if not. */
    private val active = ConcurrentHashMap<JobRunId, CompletableFuture<RunOutcome>>()

    val jobs: Collection<ScheduledJob> get() = byName.values

    fun job(name: String): ScheduledJob? = byName[name]

    fun isActive(runId: JobRunId): Boolean = active.containsKey(runId)

    /** Waits for [runId] if this process runs it; its journalled outcome either way (null for an unknown run). */
    fun await(runId: JobRunId): RunOutcome? = active[runId]?.join() ?: runs.get(runId)?.outcome

    /**
     * Claims [job] and starts a run of it; null when another run holds the claim. [fireAt] is the
     * cron fire (or interval start) the run handles; [missedFire] a late fire it catches up, which
     * is journalled MISSED and alerted in the same transaction as the claim.
     */
    fun launch(
        job: ScheduledJob,
        trigger: JobTrigger,
        scheduledFor: Instant? = null,
        fireAt: Instant? = null,
        missedFire: Instant? = null,
    ): JobExecution? {
        val now = clock.instant()
        val runId = JobRunId(Ids.newId(clock))
        val claim =
            tx.execute {
                states.ensure(job.name, now)
                // Twice the timeout: a body that outlives it is reported stuck, not taken for dead.
                val claimed =
                    states.claim(job.name, runId, trigger == JobTrigger.RETRY, now, now.plus(job.timeout.multipliedBy(2)), fireAt)
                if (claimed != null) {
                    missedFire?.let { recordMissed(job, it, now) }
                    runs.start(runId, job.name, trigger, claimed.attempt, scheduledFor, now)
                }
                claimed
            } ?: return null
        val context = JobContext(runId, trigger, claim.attempt, scheduledFor, claim.causes)
        val finished = CompletableFuture<RunOutcome>()
        active[runId] = finished
        executor.submitCompletable(Callable { execute(job, context) }).whenComplete { outcome, failure ->
            active.remove(runId)
            if (failure != null) finished.completeExceptionally(failure) else finished.complete(outcome)
        }
        return JobExecution(runId, finished)
    }

    /** A late cron fire that is too old to catch up: journalled and alerted, and counted as handled. */
    fun skipMissed(
        job: ScheduledJob,
        fire: Instant,
    ) {
        val now = clock.instant()
        tx.executeWithoutResult {
            states.advanceFire(job.name, fire, now)
            recordMissed(job, fire, now)
        }
    }

    /**
     * A claim past its time: if this process still runs the body, it is stuck (alerted, the claim
     * kept); otherwise the run died with the process, and it is ABANDONED and counts as a failed attempt.
     */
    fun expireClaim(state: JobStateRow) {
        val runId = state.runId ?: return
        val job = byName[state.name] ?: return
        if (isActive(runId)) {
            alerts.warn(
                code = "JOB_STUCK",
                text = Catalog.text("alert.JOB_STUCK", "job" to job.name, "since" to local(state.claimedUntil ?: clock.instant())),
                dedupeKey = "job-stuck:${job.name}:$runId",
            )
            return
        }
        val now = clock.instant()
        val attempt = state.attempts + 1
        val decision = policies.forJob(job).afterFailure(attempt, now)
        val retryAt = (decision as? RetryDecision.RetryAt)?.at
        tx.executeWithoutResult {
            runs.finish(runId, RunOutcome.ABANDONED, null, "the run ended with the process", retryAt, now)
            states.releaseFailed(job.name, runId, attempt, retryAt, now)
        }
        if (decision == RetryDecision.GiveUp) gaveUp(job, attempt, "the run ended with the process")
    }

    private fun execute(
        job: ScheduledJob,
        context: JobContext,
    ): RunOutcome {
        val bodyDone = CountDownLatch(1)
        val body =
            executor.submit(
                Callable {
                    try {
                        job.run(context)
                    } finally {
                        bodyDone.countDown()
                    }
                },
            )
        return try {
            succeeded(job, context, body.get(job.timeout.toMillis(), TimeUnit.MILLISECONDS))
        } catch (_: TimeoutException) {
            body.cancel(true)
            failed(job, context, RunOutcome.TIMED_OUT, "timed out after ${job.timeout}") { awaitUninterruptibly(bodyDone) }
        } catch (e: ExecutionException) {
            when (val cause = e.cause ?: e) {
                is JobRunFailed -> {
                    log.warn("Job {} attempt {} failed: {}", job.name, context.attempt, cause.message)
                    if (cause.retry) {
                        failed(job, context, RunOutcome.FAILED, cause.result.english, cause.result) {}
                    } else {
                        failedFinally(job, context, cause.result)
                    }
                }

                else -> {
                    log.warn("Job {} attempt {} failed", job.name, context.attempt, cause)
                    failed(job, context, RunOutcome.FAILED, "${cause.javaClass.simpleName}: ${cause.message}") {}
                }
            }
        } catch (_: InterruptedException) {
            // The app is shutting down: the claim expires and the next start journals it ABANDONED.
            Thread.currentThread().interrupt()
            RunOutcome.ABANDONED
        }
    }

    private fun succeeded(
        job: ScheduledJob,
        context: JobContext,
        outcome: JobOutcome,
    ): RunOutcome {
        val now = clock.instant()
        val recorded =
            when (outcome) {
                is JobOutcome.Done -> RunOutcome.SUCCEEDED
                JobOutcome.Idle -> RunOutcome.IDLE
            }
        tx.executeWithoutResult {
            if (recorded == RunOutcome.IDLE && job.schedule is Schedule.Every && context.trigger == JobTrigger.SCHEDULED) {
                runs.delete(context.runId)
            } else {
                runs.finish(context.runId, recorded, (outcome as? JobOutcome.Done)?.result, null, null, now)
            }
            states.releaseSucceeded(job.name, context.runId, now)
        }
        return recorded
    }

    /**
     * Journals the failure at once, with what the run did if it says so ([summary]); releases the
     * claim after [untilBodyReturned], with the policy's decision.
     */
    private fun failed(
        job: ScheduledJob,
        context: JobContext,
        outcome: RunOutcome,
        error: String,
        summary: Text? = null,
        untilBodyReturned: () -> Unit,
    ): RunOutcome {
        val failedAt = clock.instant()
        val decision = policies.forJob(job).afterFailure(context.attempt, failedAt)
        val retryAt = (decision as? RetryDecision.RetryAt)?.at
        runs.finish(context.runId, outcome, summary, error, retryAt, failedAt)
        untilBodyReturned()
        states.releaseFailed(job.name, context.runId, context.attempt, retryAt, clock.instant())
        if (decision == RetryDecision.GiveUp) gaveUp(job, context.attempt, error)
        return outcome
    }

    /** A failure retrying cannot change ([JobRunFailed.retry] false): journalled FAILED, the job ready again, nothing alerted. */
    private fun failedFinally(
        job: ScheduledJob,
        context: JobContext,
        result: Text,
    ): RunOutcome {
        val now = clock.instant()
        tx.executeWithoutResult {
            runs.finish(context.runId, RunOutcome.FAILED, result, result.english, null, now)
            states.releaseFinal(job.name, context.runId, now)
        }
        return RunOutcome.FAILED
    }

    private fun gaveUp(
        job: ScheduledJob,
        attempts: Int,
        error: String,
    ) {
        alerts.warn(
            code = "JOB_FAILED",
            text = Catalog.text("alert.JOB_FAILED", "job" to job.name, "attempts" to attempts, "error" to error),
            dedupeKey = "job-failed:${job.name}:${LocalDate.now(clock)}",
        )
    }

    private fun recordMissed(
        job: ScheduledJob,
        fire: Instant,
        now: Instant,
    ) {
        runs.missed(JobRunId(Ids.newId(clock)), job.name, fire, now)
        alerts.warn(
            code = "JOB_MISSED",
            text = Catalog.text("alert.JOB_MISSED", "job" to job.name, "due" to local(fire)),
            dedupeKey = "job-missed:${job.name}:$fire",
        )
    }

    /** A time as the owner reads it: Budapest wall time to the minute. */
    private fun local(at: Instant): String = LocalDateTime.ofInstant(at, clock.zone).truncatedTo(ChronoUnit.MINUTES).toString()

    private fun awaitUninterruptibly(latch: CountDownLatch) {
        var interrupted = false
        while (true) {
            try {
                latch.await()
                break
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }
}
