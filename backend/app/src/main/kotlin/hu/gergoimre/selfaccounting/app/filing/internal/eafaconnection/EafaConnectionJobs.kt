package hu.gergoimre.selfaccounting.app.filing.internal.eafaconnection

import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.nav.common.NavHttpConfig
import hu.gergoimre.selfaccounting.nav.eafa.EafaClient
import hu.gergoimre.selfaccounting.nav.eafa.EafaConfig
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.URI
import java.time.Clock
import java.time.Duration

/**
 * The Settings button "Test the eÁFA connection" runs [TEST] (on request only). Its client is built
 * here from the NAV settings, apart from the submitting client of filing.internal.eafa, so the test has
 * no way to reach an operation that changes a return.
 */
@Configuration
class EafaConnectionJobs {
    @Bean
    fun eafaConnectionCheck(
        props: AppProperties,
        audit: AuditLog,
        clock: Clock,
    ): EafaConnectionCheck {
        val nav = props.nav
        val target =
            if (nav.eafaConfigured) {
                val baseUrl = URI(nav.eafaBaseUrl)
                val config = EafaConfig(baseUrl, nav.credentials(), nav.software(), NavHttpConfig(requestTimeout = REQUEST_TIMEOUT))
                EafaConnectionTarget(EafaClient(config, clock), baseUrl, nav.taxNumberBase)
            } else {
                EafaConnectionTarget(null, null, nav.taxNumberBase)
            }
        return EafaConnectionCheck(target, audit, clock, REQUEST_TIMEOUT)
    }

    @Bean
    fun eafaConnectionTestJob(check: EafaConnectionCheck) = Job(TEST, Schedule.OnRequest, TIMEOUT, RETRY) { check.run() }

    companion object {
        const val TEST = "eafa-connection-test"

        /** The list query is light; a NAV that has not answered in 30 s is reported, not waited for. */
        private val REQUEST_TIMEOUT: Duration = Duration.ofSeconds(30)

        /** One request plus the connect timeout, with room to spare. */
        private val TIMEOUT: Duration = Duration.ofMinutes(2)

        /** Three tries in about three minutes: the owner is waiting for the answer on the screen. */
        private val RETRY = RetryPolicy(maxAttempts = 3, firstDelay = Duration.ofMinutes(1), maxDelay = Duration.ofMinutes(5))
    }
}
