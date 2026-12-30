package hu.gergoimre.selfaccounting.app.platform.events

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/** The registry's two maintenance jobs (docs/spring-platform-adoption.md §2.3, §5.3). */
@Configuration
class EventPublicationJobs {
    @Bean
    fun eventPublicationsResubmitJob(publications: EventPublications) =
        Job(RESUBMIT, Schedule.Every(EventPublications.RESUBMIT_AFTER), TIMEOUT, RetryPolicy.NONE) {
            val due = publications.resubmitDue()
            if (due == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text("job.result.eventsResubmitted", "count" to due))
        }

    @Bean
    fun eventPublicationsPruneJob(publications: EventPublications) =
        Job(PRUNE, Schedule.Cron("0 45 4 * * *"), TIMEOUT, RetryPolicy.DAILY_JOB) {
            publications.pruneCompleted()
            JobOutcome.Done(Catalog.text("job.result.eventsPruned", "days" to EventPublications.KEEP_COMPLETED.toDays()))
        }

    companion object {
        const val RESUBMIT = "event-publications-resubmit"
        const val PRUNE = "event-publications-prune"
        private val TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
