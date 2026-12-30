package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.nav.eafa.EafaConfig
import hu.gergoimre.selfaccounting.nav.eafa.EafaPreparationClient
import hu.gergoimre.selfaccounting.nav.eafa.EafaSubmissionClient
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.URI
import java.time.Clock

/** The eÁFA operations that prepare and check a return; null while NAV submission is off. Nothing here can file. */
class EafaPreparationAccess(
    val client: EafaPreparationClient?,
)

/** The eÁFA client that can also file a return; only [EafaSubmitCommands] gets it. */
class EafaSubmissionAccess(
    val client: EafaSubmissionClient?,
)

@Configuration
class EafaConnection {
    /**
     * One client for both halves, from the one NAV technical user (AppProperties.Nav), built only when
     * EAFA_BASE_URL and the NAV credentials are set.
     */
    @Bean
    fun eafaSubmissionAccess(
        props: AppProperties,
        clock: Clock,
    ): EafaSubmissionAccess {
        val nav = props.nav
        if (!nav.eafaConfigured) return EafaSubmissionAccess(null)
        check(nav.softwareId.isNotBlank() && nav.softwareDevTaxNumber.isNotBlank()) {
            "NAV_SOFTWARE_ID and NAV_SOFTWARE_DEV_TAX_NUMBER are required when EAFA_BASE_URL is set"
        }
        return EafaSubmissionAccess(EafaSubmissionClient(EafaConfig(URI(nav.eafaBaseUrl), nav.credentials(), nav.software()), clock))
    }

    @Bean
    fun eafaPreparationAccess(submission: EafaSubmissionAccess): EafaPreparationAccess = EafaPreparationAccess(submission.client)
}
