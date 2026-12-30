package hu.gergoimre.selfaccounting.app.signals.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.firstDayOf
import hu.gergoimre.selfaccounting.app.platform.common.lastDayOf
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.yearchange.CheckStatus
import hu.gergoimre.selfaccounting.core.yearchange.YearChangeCheck
import hu.gergoimre.selfaccounting.core.yearchange.YearChangeChecklistBuilder
import hu.gergoimre.selfaccounting.core.yearchange.YearChangeInput
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate

/** The year-change checklist each January: core's checks on the previous years' figures, as alerts and one closing question. */
@Component
class YearChangeReminder(
    private val profiles: ProfileService,
    private val signals: SignalService,
    private val filingInputs: FilingInputs,
    private val alerts: AlertService,
    private val questions: QuestionService,
    private val ruleBook: RuleBook,
    private val clock: Clock,
) {
    /**
     * January: core's year-change checklist for the new year. A check needing action is a WARNING
     * alert, a blocking one CRITICAL; the owner closes the checklist with the YEAR_CHANGE question.
     */
    fun yearChange(): Int {
        val today = LocalDate.now(clock)
        val year = today.year
        val profile = profiles.current()?.profile
        if (profile == null) {
            val raised =
                alerts.raise(
                    "PROFILE_MISSING",
                    Severity.WARNING,
                    Catalog.text("alert.PROFILE_MISSING", "year" to year),
                    "year-change:profile-missing:$year",
                )
            return if (raised != null) 1 else 0
        }
        val checklist = YearChangeChecklistBuilder(ruleBook).build(profile, year, today, yearChangeInput(profile, year))
        val raised = checklist.checks.filter { it.status != CheckStatus.OK }.count { raise(it, year) }
        questions.ask(
            kind = QuestionKind.YEAR_CHANGE,
            text = Catalog.text("question.YEAR_CHANGE", "year" to year, "count" to checklist.checks.count { it.status != CheckStatus.OK }),
            options = listOf(QuestionOption("DONE", "option.YEAR_CHANGE.DONE")),
            dedupeKey = "year-change:$year",
        )
        return raised
    }

    /** The previous years' figures the checklist of [year] judges. */
    private fun yearChangeInput(
        profile: TaxpayerProfile,
        year: Int,
    ): YearChangeInput {
        val previous = year - 1
        val vatFigures =
            listOf(year - 2, previous)
                .filter { it >= profile.businessStart.year }
                .mapNotNull { y -> signals.vatFigures(profile, y, lastDayOf(y)).figures }
        val previousYearVat =
            if (previous >=
                profile.businessStart.year
            ) {
                signals.vatFigures(profile, previous, lastDayOf(previous))
            } else {
                null
            }
        return YearChangeInput(
            vatFigures = vatFigures,
            previousYearRevenue = revenue(profile, previous),
            previousYearDomesticSupplies = previousYearVat?.let { it.domesticSupplies.map { s -> s.consideration }.sum(Forint.HUF) },
            lastForcedAamExitYear = lastForcedAamExitYear(),
        )
    }

    /** The revenue of [year], when the business ran then and the rule book has the year. */
    private fun revenue(
        profile: TaxpayerProfile,
        year: Int,
    ): Money? {
        if (year < profile.businessStart.year || !ruleBook.has(year)) return null
        val items = filingInputs.revenue(profile, firstDayOf(year), lastDayOf(year))
        // Revenue that cannot be recognised yet would make the HIPA band a guess: leave it out, the check then asks.
        if (items.issues.any { it.blocking }) return null
        return AtalanyEngine(ruleBook).computeYear(profile, year, items.items).revenueTotal
    }

    /** A check needing action as an alert: CRITICAL when it blocks, WARNING otherwise; whether it was new. */
    private fun raise(
        check: YearChangeCheck,
        year: Int,
    ): Boolean {
        val severity = if (check.status == CheckStatus.BLOCKED) Severity.CRITICAL else Severity.WARNING
        // The check's rule-book source is a research note for the record, not a sentence for the owner.
        val text = Catalog.text("alert.YEAR_CHANGE", "year" to year, "check" to check.message)
        return alerts.raise("YEAR_CHANGE_${check.code}", severity, text, "year-change:$year:${check.code}") != null
    }

    /**
     * The last year the AAM limit was crossed, from the app's own VAT_EXEMPTION_LIMIT_EXCEEDED
     * signal. An exit before the app was used is not known to it (see docs/app-terv.md).
     */
    private fun lastForcedAamExitYear(): Int? =
        alerts
            .dedupeKeys("VAT_EXEMPTION_LIMIT_EXCEEDED")
            .mapNotNull {
                Regex("VAT_EXEMPTION_LIMIT:(\\d{4}):100")
                    .find(it)
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
            }.maxOrNull()
}
