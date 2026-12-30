package hu.gergoimre.selfaccounting.app.reconcile.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class ReconciliationJobs {
    /** After the statement upload days (1–3.), the previous month is reconciled; a run missed by up to five days still runs. */
    @Bean
    fun monthlyReconciliationJob(reconciliation: ReconciliationService) =
        Job(
            "monthly-reconciliation",
            Schedule.Cron("0 30 7 5 * *"),
            TIMEOUT,
            POLICY,
            catchUp = CATCH_UP,
        ) {
            val checks = reconciliation.run()
            JobOutcome.Done(Catalog.text("job.result.reconciliation", "checks" to checks.size, "failed" to checks.count { !it.passed }))
        }

    private companion object {
        val TIMEOUT: Duration = Duration.ofMinutes(10)
        val POLICY = RetryPolicy(maxAttempts = 3, firstDelay = Duration.ofMinutes(10), maxDelay = Duration.ofHours(2))

        /** Until the 10th: a reconciliation that late still precedes the month's VAT deadline (the 20th). */
        val CATCH_UP: Duration = Duration.ofDays(5)
    }
}
