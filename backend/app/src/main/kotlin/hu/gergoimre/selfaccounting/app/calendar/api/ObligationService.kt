package hu.gergoimre.selfaccounting.app.calendar.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.bank.api.BankAccounts
import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.calendar.internal.ObligationDoneRepository
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.calendar.Obligation
import hu.gergoimre.selfaccounting.core.calendar.ObligationCalendar
import hu.gergoimre.selfaccounting.core.calendar.ObligationCalendarResult
import hu.gergoimre.selfaccounting.core.calendar.ObligationKind
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import org.springframework.stereotype.Service
import java.time.LocalDate

/** An obligation with whether it is done, why, and the filing that fulfils it. */
data class TrackedObligation(
    val obligation: Obligation,
    val done: Boolean,
    val doneReason: Text?,
    val filing: Filing?,
) {
    val key: String get() = obligation.key
}

data class TrackedCalendar(
    val obligations: List<TrackedObligation>,
    val calendar: ObligationCalendarResult,
) {
    val doneKeys: Set<String> get() = obligations.filter { it.done }.map { it.key }.toSet()
}

/**
 * Core's [ObligationCalendar] with done-tracking by [Obligation.key]. A filing-backed obligation is
 * done when its filing is submitted and paid (or needs no return); the owner tasks are done by what
 * happened (statements covering the month or quarter, the year-change question answered); the
 * rest are marked done by hand ([markDone]).
 */
@Service
class ObligationService(
    ruleBook: RuleBook,
    private val filings: Filings,
    private val done: ObligationDoneRepository,
    private val bankAccounts: BankAccounts,
    private val questions: QuestionService,
    private val audit: AuditLog,
    private val managedFrom: ManagedFrom,
) {
    private val calendar = ObligationCalendar(ruleBook)

    /** Obligations whose deadline is in [from]..[to], with their done state. */
    fun between(
        profile: TaxpayerProfile,
        from: LocalDate,
        to: LocalDate,
    ): TrackedCalendar {
        val result = calendar.between(profile, from, to)
        val current = filings.list(null, includeSuperseded = false)
        val manual = done.reasons().mapValues { (_, reason) -> Catalog.text("obligation.done.manual", "reason" to reason) }
        val switchover = managedFrom.get()
        val tracked =
            result.obligations.map { o ->
                val filing = filingFor(o, current)
                // A return of a period before the app took over was the accountant's: never a task, never overdue.
                // The owner's own chores and decisions stay open: the shadow calculation needs their data.
                val external =
                    switchover
                        ?.takeIf { o.kind in ACCOUNTANT_FILES && (o.period.end ?: o.period.start).isBefore(it) }
                        ?.let { Catalog.text("obligation.done.external", "managedFrom" to it) }
                val reason = manual[o.key] ?: external ?: automaticDone(profile, o, filing)
                TrackedObligation(o, reason != null, reason, filing)
            }
        return TrackedCalendar(tracked, result)
    }

    fun markDone(
        key: String,
        reason: String,
        actor: String,
    ) {
        if (!KEY.matches(key)) throw CalendarError.OBLIGATION_UNKNOWN_KEY.exception("key" to key)
        done.markDone(key, reason, actor)
        audit.record(actor, AuditAction.OBLIGATION_DONE, "obligation", null, mapOf("key" to key, "reason" to reason))
    }

    fun undo(
        key: String,
        actor: String,
    ) {
        done.undo(key)
        audit.record(actor, AuditAction.OBLIGATION_UNDONE, "obligation", null, mapOf("key" to key))
    }

    private fun filingFor(
        o: Obligation,
        current: List<Filing>,
    ): Filing? {
        val kind =
            when (o.kind) {
                ObligationKind.EU_RECAPITULATIVE_STATEMENT -> ObligationKind.VAT_RETURN
                else -> o.kind
            }
        return current.firstOrNull { f ->
            f.kind.obligation == kind && f.periodEnd == o.period.end && !f.periodStart.isAfter(o.period.start)
        }
    }

    private fun automaticDone(
        profile: TaxpayerProfile,
        o: Obligation,
        filing: Filing?,
    ): Text? =
        when (o.kind) {
            ObligationKind.VAT_RETURN, ObligationKind.CONTRIBUTIONS_RETURN, ObligationKind.LOCAL_BUSINESS_TAX_RETURN -> {
                filing?.let(::filingDone)
            }

            ObligationKind.EU_RECAPITULATIVE_STATEMENT -> {
                filing?.let(::euStatementDone)
            }

            ObligationKind.BANK_STATEMENT_UPLOAD -> {
                statementUploaded(o.period)
            }

            ObligationKind.QUIET_ACCOUNT_CHECK -> {
                quarterlyStatementUploaded(o.period)
            }

            ObligationKind.YEAR_CHANGE_CHECKLIST -> {
                answered("year-change:${o.period.start.year}", QuestionKind.YEAR_CHANGE)
            }

            // A declaration is only due to choose or leave alanyi mentesség; staying áfakörös needs none.
            ObligationKind.VAT_EXEMPTION_DECISION -> {
                if (profile.vatStatusOn(o.period.start) == VatStatus.STANDARD) Catalog.text("obligation.done.stayingInVatSystem") else null
            }

            else -> {
                null
            }
        }

    private fun filingDone(f: Filing): Text? =
        when {
            f.state == FilingState.BLOCKED -> null
            !f.required -> Catalog.text("obligation.done.notRequired", "filing" to f.id)
            f.state !in SUBMITTED -> null
            f.payableHuf?.isPositive == true && f.paidAt == null -> null
            f.paidAt != null -> Catalog.text("obligation.done.submittedAndPaid", "filing" to f.id)
            else -> Catalog.text("obligation.done.submitted", "filing" to f.id)
        }

    /** The EU recapitulative statement goes with its VAT return, or is not due without EU transactions. */
    private fun euStatementDone(f: Filing): Text? =
        when {
            f.state in SUBMITTED -> Catalog.text("obligation.done.withVatReturn", "filing" to f.id)
            f.state != FilingState.BLOCKED && a60Required(f) == false -> Catalog.text("obligation.done.noEuTransactions")
            else -> null
        }

    private fun a60Required(f: Filing): Boolean? = (f.result["vat"] as? Map<*, *>)?.get("a60Required") as? Boolean

    /** Every account with monthly statements has statements covering the month. */
    private fun statementUploaded(month: DateRange): Text? =
        if (bankAccounts.statementsUploaded(StatementCadence.MONTHLY, DateRange(month.start, month.end ?: month.start))) {
            Catalog.text("obligation.done.statementUploaded")
        } else {
            null
        }

    /**
     * Every account with quarterly statements has statements covering the quarter; before this task
     * asked for the export, it asked whether BinX moved, and a NO answered then still holds.
     */
    private fun quarterlyStatementUploaded(period: DateRange): Text? {
        val quarter = Quarter.of(period.start)
        return when {
            bankAccounts.list().none { it.statements == StatementCadence.QUARTERLY } -> {
                Catalog.text("obligation.done.noQuarterlyAccount")
            }

            bankAccounts.statementsUploaded(StatementCadence.QUARTERLY, DateRange(quarter.firstDay, quarter.lastDay)) -> {
                Catalog.text("obligation.done.statementUploaded")
            }

            questions.answerOf("binx:$quarter", QuestionKind.BINX_ACTIVITY) == "NO" -> {
                answered("binx:$quarter", QuestionKind.BINX_ACTIVITY)
            }

            else -> {
                null
            }
        }
    }

    private fun answered(
        dedupeKey: String,
        kind: String,
    ): Text? = questions.answerOf(dedupeKey, kind)?.let { Catalog.text("obligation.done.answered", "answer" to it) }

    companion object {
        private val SUBMITTED = setOf(FilingState.SUBMITTED, FilingState.ACCEPTED)

        /** The returns the accountant submits for the periods before the take-over; payments, chores and decisions stay the owner's. */
        private val ACCOUNTANT_FILES =
            setOf(
                ObligationKind.VAT_RETURN,
                ObligationKind.EU_RECAPITULATIVE_STATEMENT,
                ObligationKind.CONTRIBUTIONS_RETURN,
                ObligationKind.ANNUAL_INCOME_TAX_RETURN,
                ObligationKind.LOCAL_BUSINESS_TAX_RETURN,
            )
        private val KEY = Regex("[A-Z_]+:\\d{4}-\\d{2}-\\d{2}\\.\\.\\d{4}-\\d{2}-\\d{2}")
    }
}
