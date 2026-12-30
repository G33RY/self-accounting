package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.config.ServingOnly
import hu.gergoimre.selfaccounting.app.platform.events.EventPublications
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import java.time.Duration

/** A job that runs once each time the serving app starts (trigger STARTUP); a failure is alerted and the next start retries. */
class StartupJob(
    override val name: String,
    override val timeout: Duration,
    private val body: (JobContext) -> JobOutcome,
) : ScheduledJob {
    override val schedule: Schedule = Schedule.OnRequest
    override val retry: RetryPolicy = RetryPolicy.NONE

    override fun run(context: JobContext): JobOutcome = body(context)
}

/**
 * At start: runs that died with the previous process are journalled ABANDONED, events their
 * listeners had not finished are delivered again, then the start-up jobs run one after the other and
 * are awaited, so the app serves with their work done.
 */
@Component
@ServingOnly
class StartupJobs(
    private val dispatcher: JobDispatcher,
    private val requests: JobRequests,
    private val runner: JobRunner,
    private val publications: EventPublications,
    private val props: AppProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @EventListener(ApplicationReadyEvent::class)
    @Order(0)
    fun onStart() {
        dispatcher.expireClaims()
        // Background delivery, like the scheduler, is the serving app's; tests deliver events themselves.
        if (props.scheduling.enabled) publications.resubmitOutstanding()
        for (job in runner.jobs.filterIsInstance<StartupJob>()) {
            try {
                log.info("Start-up job {}: {}", job.name, requests.start(job.name, JobTrigger.STARTUP).await())
            } catch (e: AppException) {
                if (e.errorType != JobError.ALREADY_RUNNING) throw e
                // Its claim from before the restart has not expired yet; the next start runs it.
                log.warn("Start-up job {} skipped: {}", job.name, e.message)
            }
        }
    }
}
