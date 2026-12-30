package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSource
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerRegister
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.nav.onlineszamla.OnlineSzamlaClient
import hu.gergoimre.selfaccounting.nav.onlineszamla.OnlineSzamlaConfig
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.URI
import java.time.Clock
import java.time.LocalDate

/** Used when any NAV_* setting is missing: the sync job records a skipped run. */
object DisabledInvoiceSource : InvoiceSource {
    override val enabled = false

    override fun fetch(
        direction: InvoiceDirection,
        from: LocalDate,
        to: LocalDate,
    ): List<SourceInvoice> = error("NAV Online Számla is not configured (NAV_* settings)")
}

/** The NAV Online Számla client; null when any NAV_* setting is missing. */
class NavConnection(
    val client: OnlineSzamlaClient?,
)

@Configuration
class NavConfig {
    /**
     * NAV Online Számla when the NAV credentials are present; the technical user's törzsszám is
     * NAV_TAX_NUMBER's first 8 digits. Credentials without NAV_SOFTWARE_ID stop the start-up.
     */
    @Bean
    fun navConnection(
        props: AppProperties,
        clock: Clock,
    ): NavConnection {
        val nav = props.nav
        if (!nav.configured) return NavConnection(null)
        check(nav.softwareId.isNotBlank() && nav.softwareDevTaxNumber.isNotBlank()) {
            "NAV_SOFTWARE_ID and NAV_SOFTWARE_DEV_TAX_NUMBER are required when the NAV credentials are set"
        }
        return NavConnection(OnlineSzamlaClient(OnlineSzamlaConfig(URI(nav.baseUrl), nav.credentials(), nav.software()), clock))
    }

    @Bean
    fun invoiceSource(connection: NavConnection): InvoiceSource = connection.client?.let(::NavInvoiceSource) ?: DisabledInvoiceSource

    @Bean
    fun taxpayerRegister(connection: NavConnection): TaxpayerRegister = NavTaxpayerRegister(connection.client)
}
