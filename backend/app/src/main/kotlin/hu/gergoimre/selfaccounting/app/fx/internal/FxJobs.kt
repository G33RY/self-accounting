package hu.gergoimre.selfaccounting.app.fx.internal

import hu.gergoimre.selfaccounting.app.fx.api.BaseRateFetch
import hu.gergoimre.selfaccounting.app.fx.api.BaseRateService
import hu.gergoimre.selfaccounting.app.fx.api.FxRateService
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRunFailed
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

@Configuration
class FxJobs {
    /** MNB publishes on working days only: on a weekday holiday the run is idle. Gaps left behind are backfilled. */
    @Bean
    fun mnbRatesJob(
        fx: FxRateService,
        ruleBook: RuleBook,
        requests: JobRequests,
        clock: Clock,
    ) = Job(MNB_RATES, Schedule.Cron("0 30 12 * * MON-FRI"), Duration.ofMinutes(2), POLICY) {
        if (!ruleBook.workingDays.isWorkingDay(LocalDate.now(clock))) return@Job JobOutcome.Idle
        val result = fx.fetchRecent()
        if (fx.hasMissing()) requests.request(MNB_RATES_BACKFILL)
        JobOutcome.Done(Catalog.text("job.result.mnbRates", "rates" to result.rates, "from" to result.from, "to" to result.to))
    }

    /** The rates stored items need that the table lacks, back to the earliest such date. */
    @Bean
    fun mnbRatesBackfillJob(fx: FxRateService) =
        Job(MNB_RATES_BACKFILL, Schedule.OnRequest, BACKFILL_TIMEOUT, POLICY) {
            val result = fx.fillMissing()
            result.error?.let { throw MnbException(it) }
            JobOutcome.Done(Catalog.text("job.result.mnbRatesBackfill", "missing" to result.missing, "stored" to result.stored))
        }

    /**
     * Every day, weekends too: the base rate is known only up to the day it was last checked, and a
     * self-check may be filed on any day. MNB's failure is retried; an answer that cannot be used has
     * already alerted the owner, and trying again the same day would give the same answer.
     */
    @Bean
    fun mnbBaseRateJob(baseRates: BaseRateService) =
        Job(MNB_BASE_RATE, Schedule.Cron("0 15 6 * * *"), Duration.ofMinutes(2), POLICY) {
            when (val result = baseRates.fetch()) {
                null -> {
                    JobOutcome.Idle
                }

                is BaseRateFetch.Stored -> {
                    val percent = result.current.rate.movePointRight(2)
                    JobOutcome.Done(Catalog.text("job.result.mnbBaseRate", "percent" to percent, "since" to result.current.from))
                }

                is BaseRateFetch.Rejected -> {
                    throw JobRunFailed(Catalog.text("job.result.mnbBaseRateRejected"), retry = false)
                }
            }
        }

    companion object {
        const val MNB_BASE_RATE = "mnb-base-rate"
        const val MNB_RATES = "mnb-rates"
        const val MNB_RATES_BACKFILL = "mnb-rates-backfill"
        private val POLICY = RetryPolicy(maxAttempts = 3, firstDelay = Duration.ofMinutes(10), maxDelay = Duration.ofHours(1))
        private val BACKFILL_TIMEOUT = Duration.ofMinutes(10)
    }
}
