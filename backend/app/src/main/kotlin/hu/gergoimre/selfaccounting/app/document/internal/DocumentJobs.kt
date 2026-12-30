package hu.gergoimre.selfaccounting.app.document.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class DocumentJobs {
    /** Every stored original still exists (a bounded batch a day; see StorageIntegrity). */
    @Bean
    fun storageIntegrityJob(integrity: StorageIntegrity) =
        Job(
            "storage-integrity",
            Schedule.Cron("0 30 5 * * *"),
            TIMEOUT,
            POLICY,
        ) {
            val result = integrity.check()
            JobOutcome.Done(Catalog.text("job.result.storageIntegrity", "checked" to result.checked, "missing" to result.missing))
        }

    private companion object {
        val TIMEOUT: Duration = Duration.ofMinutes(10)
        val POLICY = RetryPolicy(maxAttempts = 3, firstDelay = Duration.ofMinutes(10), maxDelay = Duration.ofHours(1))
    }
}
