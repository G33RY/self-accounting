package hu.gergoimre.selfaccounting.app.intake.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class IntakeJobs {
    /** The sweep over mails whose processing failed and is due again (§5.4). */
    @Bean
    fun intakeRetryJob(mails: IntakeMails) =
        Job(IntakeMails.JOB, Schedule.Every(INTERVAL), TIMEOUT, RetryPolicy.NONE) {
            val tried = mails.retryDue()
            if (tried == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text("job.result.retried", "count" to tried))
        }

    private companion object {
        val INTERVAL: Duration = Duration.ofMinutes(1)
        val TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}
