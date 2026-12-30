package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.core.calendar.Obligation
import hu.gergoimre.selfaccounting.core.calendar.ObligationCalendar
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import org.springframework.stereotype.Component
import java.time.LocalDate

/** A return's deadline from core's obligation calendar (the law, not the calendar module's done-tracking). */
@Component
class FilingDeadlines(
    ruleBook: RuleBook,
) {
    private val calendar = ObligationCalendar(ruleBook)

    /**
     * The earliest deadline of a return the app files itself (a VAT, 2658 or HIPA return whose period
     * ends on or after [managedFrom]); null when the calendar has none within 15 months.
     */
    fun firstAppReturnDeadline(
        profile: TaxpayerProfile,
        managedFrom: LocalDate,
    ): LocalDate? {
        val returns = FilingKind.entries.map { it.obligation }.toSet()
        return calendar
            .between(profile, managedFrom, managedFrom.plusMonths(FIRST_DEADLINE_MONTHS))
            .obligations
            .filter { it.kind in returns && !(it.period.end ?: it.period.start).isBefore(managedFrom) }
            .minOfOrNull { it.deadline }
    }

    /** The obligation of [kind] for exactly this filing period, for the filing's deadline. */
    fun forFiling(
        profile: TaxpayerProfile,
        kind: FilingKind,
        start: LocalDate,
        end: LocalDate,
    ): Obligation? =
        calendar
            .between(profile, end, end.plusMonths(MAX_DEADLINE_MONTHS))
            .obligations
            .firstOrNull { it.kind == kind.obligation && it.period.start == start && it.period.end == end }

    companion object {
        private const val MAX_DEADLINE_MONTHS = 6L
        private const val FIRST_DEADLINE_MONTHS = 15L
    }
}
