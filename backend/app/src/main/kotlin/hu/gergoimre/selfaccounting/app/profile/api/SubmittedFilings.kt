package hu.gergoimre.selfaccounting.app.profile.api

import java.time.LocalDate

/** A submitted or accepted filing's kind and period. */
data class SubmittedPeriod(
    val kind: String,
    val start: LocalDate,
    val end: LocalDate,
)

/** The filing module's submitted and accepted filings, which a retroactive profile change may affect. */
interface SubmittedFilings {
    /** Filings submitted or accepted whose period ends on or after [from], by period start. */
    fun submittedPeriodsEndingFrom(from: LocalDate): List<SubmittedPeriod>
}
