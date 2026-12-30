package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.inbox.api.AlertDraft
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/**
 * While NAV refuses the invoice queries for lack of the technical user's right, one alert says which
 * right to give; it closes at the next fetch NAV answers. NAV's FORBIDDEN means "the technical user in
 * the request does not have the rights to query the endpoint service" (Online Számla interface
 * specification). The spec names no right per operation; NAV support named it in
 * https://github.com/nav-gov-hu/Online-Invoice/issues/579: the invoice queries need "Számlák
 * lekérdezése", while "Saját számlák lekérdezése" covers only outbound invoices that same technical
 * user sent, and the two cannot both be granted.
 */
@Component
class NavInvoiceQueryPermissionAlert(
    private val alerts: AlertService,
) {
    fun refused() {
        alerts.follow(TOPIC, AlertDraft(CODE, Severity.WARNING, Catalog.text("alert.$CODE"), dedupeKey = TOPIC))
    }

    fun answered() {
        alerts.follow(TOPIC, null)
    }

    private companion object {
        const val CODE = "NAV_INVOICE_QUERY_FORBIDDEN"
        const val TOPIC = "nav-invoice-query-forbidden"
    }
}
