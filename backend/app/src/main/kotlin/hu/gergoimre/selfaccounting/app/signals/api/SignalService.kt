package hu.gergoimre.selfaccounting.app.signals.api

import hu.gergoimre.selfaccounting.app.filing.api.TaxReserveService
import hu.gergoimre.selfaccounting.app.inbox.api.AlertDraft
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.lastDayOf
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.signals.internal.SignalInputs
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.signals.DomesticSupply
import hu.gergoimre.selfaccounting.core.signals.Signal
import hu.gergoimre.selfaccounting.core.signals.Signals
import hu.gergoimre.selfaccounting.core.yearchange.VatYearFigures
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import hu.gergoimre.selfaccounting.core.signals.Severity as SignalSeverity

/**
 * Feeds core's [Signals] from the database once a day and raises each signal as an alert keyed by
 * its dedupe key: WARNING and CRITICAL also reach Telegram, INFO stays on the web.
 */
@Service
class SignalService(
    private val profiles: ProfileService,
    private val inputs: SignalInputs,
    private val alerts: AlertService,
    private val reserves: TaxReserveService,
    private val ruleBook: RuleBook,
    private val clock: Clock,
) {
    private val signals = Signals(ruleBook)
    private val atalany = AtalanyEngine(ruleBook)

    fun signals(): List<Signal> {
        val profile = profiles.current()?.profile ?: return emptyList()
        val today = LocalDate.now(clock)
        val year = today.year
        val result = mutableListOf<Signal>()
        result += signals.provisionalRulesInUse(year)
        if (!ruleBook.has(year)) return result

        val revenue = inputs.revenueSoFar(profile, today)
        val yearResult = atalany.computeYear(profile, year, revenue)
        result += signals.atalanyCapUsage(year, yearResult.revenueTotal, yearResult.revenueCap)
        result += signals.taxFreePartUsedUp(year, yearResult.revenueLeftTaxFree)
        result += vatSignals(profile, today)
        reserves.on(profile, today)?.let { result += signals.reserve(it.reserve) }

        val calendar = inputs.deadlines(profile, today)
        result += signals.deadlines(calendar.obligations.map { it.obligation }, calendar.doneKeys, today)

        for ((account, months) in inputs.uploadedMonths(profile, today)) {
            result += signals.missingBankStatements(profile, account, months, today)
        }
        for ((account, quarters) in inputs.uploadedQuarters(profile, today)) {
            result += signals.missingQuarterlyStatements(profile, account, quarters, today)
        }

        val supplyDateWaits = inputs.supplyDateWaits()
        result +=
            signals.supplyDatesMissing(
                supplyDateWaits.map { "${it.invoiceId}" to it.what },
                inputs.keyOf(supplyDateWaits.map { "${it.invoiceId}" }),
            )
        val uncategorised = inputs.uncategorised(supplyDateWaits)
        result += signals.uncategorisedItems(uncategorised.count, uncategorised.oldest, uncategorised.itemsKey)
        return result
    }

    /** The AAM limit while VAT-exempt, and the outlook on the VAT filing frequency. */
    private fun vatSignals(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): List<Signal> {
        val year = today.year
        val result = mutableListOf<Signal>()
        val ytd = vatFigures(profile, year, today)
        if (profile.vatStatusOn(today) == VatStatus.SMALL_BUSINESS_EXEMPT) {
            result += signals.vatExemptionLimit(year, ytd.domesticSupplies, profile.businessStart.takeIf { it.year == year })
        }
        val frequency = profile.vatFrequencyOn(today)
        if (frequency != null && ytd.figures != null) {
            val lastYear = if (profile.businessStart.year < year) vatFigures(profile, year - 1, lastDayOf(year - 1)).figures else null
            result += signals.vatFrequencyOutlook(profile, today, frequency, ytd.figures, lastYear)
        }
        return result
    }

    /**
     * Raises every signal as an alert; returns how many were new. An event's signal is raised once
     * per dedupe key. A [Signal.current] one is a state: its open alert follows it
     * ([AlertService.follow]), news by [Signal.isNewsAgainst], and closes once the signal is gone. A
     * deadline's reminders close once its obligation is done.
     */
    fun raise(): Int {
        closeDoneDeadlines()
        val (states, events) = signals().partition { it.current }
        val raised = events.count { s -> alerts.raise(s.code, severity(s), text(s), dedupeKey(s.dedupeKey)) != null }
        val followed =
            Signals.CURRENT.count { code ->
                val s = states.singleOrNull { it.code == code }
                val draft = s?.let { draft(it) }
                alerts.follow(dedupeKey("$code:"), draft) { open -> s?.isNewsAgainst(open.params) ?: true } != null
            }
        return raised + followed
    }

    /** Closes the reminders of obligations done since they were raised: filed, marked done, or the accountant's. */
    private fun closeDoneDeadlines() {
        val profile = profiles.current()?.profile ?: return
        val done = inputs.doneObligations(profile, LocalDate.now(clock))
        alerts.retireGone(dedupeKey(Signals.DEADLINE_KEY_PREFIX)) { key ->
            Signals.deadlineObligation(key.removePrefix(dedupeKey(""))) in done
        }
    }

    /** [s] as an alert: one about a single invoice links to it, and [Signal.details] go under its text. */
    private fun draft(s: Signal): AlertDraft {
        val invoice =
            s.data["invoiceIds"]
                ?.split(",")
                ?.singleOrNull()
                ?.let { InvoiceId(UUID.fromString(it)) }
        return AlertDraft(
            s.code,
            severity(s),
            text(s),
            dedupeKey(s.dedupeKey),
            subjectType = invoice?.let { "invoice" },
            subjectId = invoice,
            details = s.details,
        )
    }

    private fun severity(s: Signal) =
        when (s.severity) {
            SignalSeverity.INFO -> Severity.INFO
            SignalSeverity.WARNING -> Severity.WARNING
            SignalSeverity.CRITICAL -> Severity.CRITICAL
        }

    private fun text(s: Signal) = Text(Signal.CATALOG_PREFIX + s.key, s.params, s.message)

    private fun dedupeKey(signalKey: String) = "signal:$signalKey"

    data class YearVat(
        val figures: VatYearFigures?,
        val domesticSupplies: List<DomesticSupply>,
    )

    /**
     * The year's VAT figures for the frequency rules from core's engine on the year's lines up to
     * [until]: elszámolandó adó is row 36 minus row 76, sales the net of the sale lines.
     */
    fun vatFigures(
        profile: TaxpayerProfile,
        year: Int,
        until: LocalDate,
    ): YearVat = inputs.vatFigures(profile, year, until)
}
