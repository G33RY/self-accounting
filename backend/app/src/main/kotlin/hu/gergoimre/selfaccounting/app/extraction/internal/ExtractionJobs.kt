package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class ExtractionJobs {
    /** The sweep over documents due for extraction; each document retries on its own (§5.4). */
    @Bean
    fun extractionJob(extraction: ExtractionService) =
        Job(ExtractionService.JOB, Schedule.Every(Duration.ofMinutes(1)), ExtractionService.SWEEP_TIMEOUT, RetryPolicy.NONE) {
            val run = extraction.processPending()
            if (run.processed == 0) {
                JobOutcome.Idle
            } else {
                JobOutcome.Done(
                    Catalog.text(
                        "job.result.extraction",
                        "processed" to run.processed,
                        "drafts" to run.drafts,
                        "manual" to run.manual,
                        "failed" to run.failed,
                    ),
                )
            }
        }

    /**
     * Foreign purchases waiting for what their document may print, read once more each. More than a
     * batch requests another run, but only after a run that read something: every reading takes an
     * invoice off the list, so the runs end.
     */
    @Bean
    fun billingBackfillJob(
        backfill: BillingBackfill,
        requests: JobRequests,
    ) = Job(BillingBackfill.JOB, Schedule.OnRequest, BACKFILL_TIMEOUT, BACKFILL_POLICY) {
        val run = backfill.run() ?: return@Job JobOutcome.Idle
        if (run.remaining > 0 && run.read > 0) requests.request(BillingBackfill.JOB)
        if (run.failed > 0) throw ExtractionException("Billing backfill: ${run.failed} readings failed")
        JobOutcome.Done(
            Catalog.text("job.result.billingBackfill", "read" to run.read, "filled" to run.filled, "remaining" to run.remaining),
        )
    }

    /**
     * Purchases whose items the AI may have folded into one line, read once more each, only when asked.
     * More than a batch requests another run, but only after a run that read something.
     */
    @Bean
    fun itemLinesRereadJob(
        reread: ItemLinesReread,
        requests: JobRequests,
    ) = Job(ItemLinesReread.JOB, Schedule.OnRequest, BACKFILL_TIMEOUT, BACKFILL_POLICY) {
        val run = reread.run() ?: return@Job JobOutcome.Idle
        if (run.remaining > 0 && run.read > 0) requests.request(ItemLinesReread.JOB)
        if (run.failed > 0) throw ExtractionException("Item re-read: ${run.failed} readings failed")
        JobOutcome.Done(
            Catalog.text("job.result.itemLinesReread", "read" to run.read, "taken" to run.taken, "remaining" to run.remaining),
        )
    }

    private companion object {
        val BACKFILL_TIMEOUT: Duration = Duration.ofMinutes(15)
        val BACKFILL_POLICY = RetryPolicy(maxAttempts = 3, firstDelay = Duration.ofMinutes(10), maxDelay = Duration.ofHours(1))
    }
}
