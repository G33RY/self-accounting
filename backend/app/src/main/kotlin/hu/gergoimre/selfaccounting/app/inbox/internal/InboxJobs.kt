package hu.gergoimre.selfaccounting.app.inbox.internal

import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class InboxJobs {
    /** The sweep over Telegram sends due again; each notification retries on its own (§5.4). */
    @Bean
    fun notificationRetryJob(notifications: NotificationService) =
        Job(NotificationService.JOB, Schedule.Every(INTERVAL), TIMEOUT, RetryPolicy.NONE) {
            val tried = notifications.retryDue()
            if (tried == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text("job.result.retried", "count" to tried))
        }

    private companion object {
        val INTERVAL: Duration = Duration.ofMinutes(1)
        val TIMEOUT: Duration = Duration.ofMinutes(2)
    }
}
