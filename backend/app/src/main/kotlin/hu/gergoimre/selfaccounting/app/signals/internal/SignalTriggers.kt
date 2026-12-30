package hu.gergoimre.selfaccounting.app.signals.internal

import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionCategorised
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionsImported
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChanged
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.events.InvoiceClassificationChanged
import hu.gergoimre.selfaccounting.app.partner.events.PartnerDecisionsChanged
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.profile.events.ProfileChanged
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChange
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChanged
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * Changes that alter what waits for a category or for a supply date, or the tax reserve: each requests a `signals` run,
 * so those alerts follow them instead of waiting for the next morning. The run
 * comes on a later tick, after the owning module's own listener has classified again.
 */
@Component
class SignalTriggers(
    private val requests: JobRequests,
) {
    @ApplicationModuleListener
    fun on(event: QuestionAnswered) {
        if (event.kind in CATEGORY_QUESTIONS) requests.request(SIGNALS, Catalog.text("signals.cause.categoryAnswered"))
    }

    /** Only incoming money counts among the items waiting for a category. */
    @ApplicationModuleListener
    fun on(event: BankTransactionCategorised) {
        if (event.incoming) requests.request(SIGNALS, Catalog.text("signals.cause.bankCategorised"))
    }

    @ApplicationModuleListener
    fun on(event: BankTransactionsImported) {
        requests.request(SIGNALS, Catalog.text("signals.cause.bankImport", "count" to event.added))
    }

    /** An invoice's treatment was decided or its supply date settled (or the other way round). */
    @ApplicationModuleListener
    fun on(event: InvoiceClassificationChanged) {
        requests.request(SIGNALS, Catalog.text(if (event.waits) "signals.cause.invoiceWaits" else "signals.cause.invoiceSettled"))
    }

    /**
     * A supplier's invoices now fall due on issue, or no longer do: their supply dates settle or wait
     * again. Heard here too, as an invoice whose lines the owner set by hand is never sorted again.
     */
    @ApplicationModuleListener
    fun on(event: PartnerDecisionsChanged) {
        if (event.movesSupplyDates()) requests.request(SIGNALS, Catalog.text("partner.cause.dueOnIssue"))
    }

    /** What the returns owe or what is paid on them changed, or a return was filed: the reserve and the deadline reminders follow it. */
    @ApplicationModuleListener
    fun on(event: FilingFiguresChanged) {
        requests.request(SIGNALS, Catalog.text("signals.cause.filingFigures.${event.change}"))
    }

    /** A new profile version changes what is owed (the contributions, the HIPA days, the VAT status). */
    @ApplicationModuleListener
    fun on(event: ProfileChanged) {
        requests.request(SIGNALS, Catalog.text("signals.cause.profileChanged", "version" to event.profileVersion))
    }

    /**
     * The month the app files from moved: the returns before it are the accountant's, so their deadline
     * reminders close. A return made straight as the accountant's is no new version, so no
     * FilingFiguresChanged asks for this run.
     */
    @ApplicationModuleListener
    fun on(event: SettingsChanged) {
        if (event.change == SettingsChange.MANAGED_FROM || event.change == SettingsChange.MANAGED_FROM_ENVIRONMENT) {
            requests.request(SIGNALS, Catalog.text("signals.cause.managedFrom", "managedFrom" to event.managedFrom))
        }
    }

    private companion object {
        /** The job of `SignalJobs.signalsJob`. */
        const val SIGNALS = "signals"

        /** Answers that categorise something: a bank row, a partner's VAT treatment, a document that is no invoice. */
        val CATEGORY_QUESTIONS = setOf(QuestionKind.BANK_CATEGORY, QuestionKind.SUPPLIER_VAT_TREATMENT, QuestionKind.DOCUMENT_NOT_INVOICE)
    }
}
