package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/**
 * The two runs of [EafaPreparation]'s sweep: [PREPARE] at once on approval or an owner's button, and
 * [STATUS] every 5 minutes for NAV's check and the rows waiting on it. Both prepare and query only;
 * neither can file a return.
 */
@Configuration
class EafaJobs {
    @Bean
    fun eafaPrepareJob(preparation: EafaPreparation) = Job(PREPARE, Schedule.OnRequest, TIMEOUT, RetryPolicy.NONE) { sweep(preparation) }

    @Bean
    fun eafaStatusJob(preparation: EafaPreparation) =
        Job(STATUS, Schedule.Cron("0 */5 * * * *"), TIMEOUT, RetryPolicy.NONE) { sweep(preparation) }

    private fun sweep(preparation: EafaPreparation): JobOutcome {
        val count = preparation.sweep()
        return if (count == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text("job.result.eafa", "count" to count))
    }

    companion object {
        const val PREPARE = "eafa-prepare"
        const val STATUS = "eafa-status"

        /** A sweep makes at most a few NAV calls per row, each limited to 70 s by the client. */
        private val TIMEOUT = Duration.ofMinutes(20)
    }
}
