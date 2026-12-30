package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient.Companion.isMissingPermission
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

@Configuration
class NavJobs {
    /**
     * Daily, and from the documents page. Progress is saved per window, so a retry resumes where a failure
     * stopped. Any NAV error fails the run; a refusal for the technical user's missing right also keeps
     * [NavInvoiceQueryPermissionAlert] open until a sync fetches again.
     */
    @Bean
    fun navSyncJob(
        nav: NavSyncService,
        permissionAlert: NavInvoiceQueryPermissionAlert,
    ) = Job(NAV_SYNC, Schedule.Cron("0 0 6 * * *"), TIMEOUT, RetryPolicy.DAILY_JOB) {
        val result =
            try {
                nav.sync()
            } catch (e: NavApiException) {
                if (e.isMissingPermission) permissionAlert.refused()
                throw e
            }
        if (result.skipped == null) permissionAlert.answered()
        JobOutcome.Done(
            result.skipped?.let { Catalog.text("job.result.skipped", "reason" to it) }
                ?: Catalog.text("job.result.navSync", "created" to result.created, "existing" to result.existing),
        )
    }

    companion object {
        const val NAV_SYNC = "nav-sync"

        /** A first sync reads a year and a half in 35-day windows, each window a few NAV queries. */
        private val TIMEOUT = Duration.ofMinutes(20)
    }
}
