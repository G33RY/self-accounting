package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.FilingPaymentService
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparisons
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class FilingJobs {
    /**
     * Daily, on request (a changed setting, the owner's button), and then the shadow comparison; the
     * causes are listed on what it changes.
     */
    @Bean
    fun filingsRefreshJob(
        filings: FilingService,
        shadow: ShadowComparisons,
    ) = Job(FILINGS_REFRESH, Schedule.Cron("0 0 7 * * *"), REFRESH_TIMEOUT, POLICY) { context ->
        val summary = filings.refreshAll(context.causes)
        shadow.check()
        JobOutcome.Done(
            summary.note?.let { Catalog.text("job.result.skipped", "reason" to it) } ?: Catalog.text(
                "job.result.filingsRefresh",
                "computed" to summary.computed,
                "created" to summary.created,
                "selfRevisions" to summary.selfRevisions,
            ),
        )
    }

    /** After the bank and the filings are fresh: tax debits mark filings paid. */
    @Bean
    fun taxPaymentMatchingJob(
        payments: FilingPaymentService,
        shadow: ShadowComparisons,
    ) = Job(TAX_PAYMENT_MATCHING, Schedule.Cron("0 15 7 * * *"), MATCHING_TIMEOUT, POLICY) {
        val summary = payments.matchPayments()
        shadow.check()
        JobOutcome.Done(
            Catalog.text(
                "job.result.taxPaymentMatching",
                "matched" to summary.matched,
                "filingsPaid" to summary.filingsPaid,
                "alerts" to summary.alerts,
            ),
        )
    }

    companion object {
        const val FILINGS_REFRESH = "filings-refresh"
        const val TAX_PAYMENT_MATCHING = "tax-payment-matching"
        private val POLICY = RetryPolicy(maxAttempts = 3, firstDelay = Duration.ofMinutes(2), maxDelay = Duration.ofMinutes(30))
        private val REFRESH_TIMEOUT = Duration.ofMinutes(10)
        private val MATCHING_TIMEOUT = Duration.ofMinutes(5)
    }
}
