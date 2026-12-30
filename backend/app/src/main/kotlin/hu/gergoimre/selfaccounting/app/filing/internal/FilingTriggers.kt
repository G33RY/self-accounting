package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionsImported
import hu.gergoimre.selfaccounting.app.bank.events.InvoicePaymentDaysChanged
import hu.gergoimre.selfaccounting.app.invoice.events.NavInvoicesRemapped
import hu.gergoimre.selfaccounting.app.partner.events.PartnerDecisionsChanged
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.profile.events.ProfileChanged
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChange
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChanged
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * What other modules' changes mean for the returns (docs/spring-platform-adoption.md §2.3): each
 * requests a job run with the change as its cause; requests made before the run coalesce into it.
 */
@Component
class FilingTriggers(
    private val requests: JobRequests,
) {
    @ApplicationModuleListener
    fun on(event: ProfileChanged) {
        requests.request(FilingJobs.FILINGS_REFRESH, Catalog.text("filing.cause.profile", "version" to event.profileVersion))
    }

    @ApplicationModuleListener
    fun on(event: SettingsChanged) {
        val cause =
            when (event.change) {
                SettingsChange.MANAGED_FROM_ENVIRONMENT -> Catalog.text("filing.cause.managedFromEnv", "managedFrom" to event.managedFrom)
                SettingsChange.MANAGED_FROM, SettingsChange.OPENING_VAT_CARRY_FORWARD -> Catalog.text("filing.cause.settings")
                SettingsChange.OWN_TAX_NUMBER -> Catalog.text("settings.cause.ownTaxNumber")
            }
        requests.request(FilingJobs.FILINGS_REFRESH, cause)
    }

    @ApplicationModuleListener
    fun on(event: BankTransactionsImported) {
        requests.request(FilingJobs.TAX_PAYMENT_MATCHING, Catalog.text("filing.cause.bankImport", "count" to event.added))
    }

    @ApplicationModuleListener
    fun on(event: InvoicePaymentDaysChanged) {
        requests.request(FilingJobs.FILINGS_REFRESH, Catalog.text("filing.cause.paymentDays", "count" to event.invoiceIds.size))
    }

    /** Invoices whose line VAT the NAV remap corrected: one refresh for the batch, whatever returns hold them. */
    @ApplicationModuleListener
    fun on(event: NavInvoicesRemapped) {
        requests.request(FilingJobs.FILINGS_REFRESH, Catalog.text("filing.cause.navRemap", "count" to event.invoiceIds.size))
    }

    /** The returns read the partner's decision when they are computed, so a refresh is all they need. */
    @ApplicationModuleListener
    fun on(event: PartnerDecisionsChanged) {
        if (event.movesSupplyDates()) requests.request(FilingJobs.FILINGS_REFRESH, Catalog.text("partner.cause.dueOnIssue"))
    }
}
