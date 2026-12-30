package hu.gergoimre.selfaccounting.app.signals.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class SignalJobs {
    /** Deadlines (7/3/1/0 days and overdue), thresholds, reserve and missing statements, as alerts. */
    @Bean
    fun signalsJob(signals: SignalService) =
        Job("signals", Schedule.Cron("0 0 8 * * *"), TIMEOUT, RetryPolicy.DAILY_JOB) {
            JobOutcome.Done(Catalog.text("job.result.alertsRaised", "count" to signals.raise()))
        }

    private companion object {
        val TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
