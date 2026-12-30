package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.core.Issue

/**
 * What a reading of an invoice's document found wrong with its own lines, kept with the invoice's
 * source issues while those lines stand: lines replaced (by NAV, the owner or another reading) take
 * their findings with them.
 */
object ReadingIssues {
    /** The items read do not match the printed VAT summary of their rate. */
    const val LINES_DISAGREE_WITH_VAT_SUMMARY = "READ_LINES_DISAGREE_WITH_VAT_SUMMARY"

    private val CODES = setOf(LINES_DISAGREE_WITH_VAT_SUMMARY)

    fun of(issues: List<Issue>): List<Issue> = issues.filter { it.code in CODES }

    /** [issues] once the lines they speak of are replaced by lines whose reading found [found]. */
    fun replaced(
        issues: List<Issue>,
        found: List<Issue> = emptyList(),
    ): List<Issue> = issues.filterNot { it.code in CODES } + of(found)
}
