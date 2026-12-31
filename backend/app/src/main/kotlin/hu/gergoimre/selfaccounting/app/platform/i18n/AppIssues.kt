package hu.gergoimre.selfaccounting.app.platform.i18n

import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.core.Issue
import java.util.UUID

/**
 * An issue the app raises (next to core's): catalog key `issue.<code>` or, when one code has
 * differently worded cases, `issue.<code>.<variant>`. The English rendering is the issue's message.
 */
fun issue(
    code: String,
    blocking: Boolean,
    vararg params: Pair<String, Any?>,
    variant: String? = null,
): Issue = issue(code, blocking, params.asList(), variant)

/** [issue] with its parameters as a list, for callers that assemble them (e.g. the invoice they concern and more). */
fun issue(
    code: String,
    blocking: Boolean,
    params: List<Pair<String, Any?>>,
    variant: String? = null,
): Issue {
    val key = if (variant == null) code else "$code.$variant"
    val text = Catalog.text("issue.$key", params)
    return Issue(code = code, message = text.english, blocking = blocking, params = text.params, key = key)
}

/**
 * One issue per code: issues that repeat per invoice or per item (an unconfirmed invoice, a missing
 * MNB rate) become one, with how many there are, the invoices concerned (`invoiceIds`), and the
 * first one's text. Exact duplicates count once. The order of first appearance is kept.
 */
object IssueAggregation {
    /** Codes worded for many; any other repeated code reads "{first} (and {more} more like it)". */
    private val MANY =
        mapOf(
            "INVOICE_NOT_REVIEWED" to "issue.INVOICE_NOT_REVIEWED.many",
            "INVOICE_NO_LINES" to "issue.INVOICE_NO_LINES.many",
            "INVOICE_UNCLASSIFIED" to "issue.INVOICE_UNCLASSIFIED.many",
            "CREDIT_UNREVIEWED" to "issue.CREDIT_UNREVIEWED.many",
            "FX_RATE_MISSING" to "issue.FX_RATE_MISSING.many",
            "ASSET_UNDECIDED_GOODS" to "issue.ASSET_UNDECIDED_GOODS.many",
        )
    private const val REPEATED = "issue.REPEATED"

    fun aggregate(issues: List<Issue>): List<Issue> =
        issues
            .distinct()
            .groupBy { it.code }
            .values
            .map { group -> if (group.size == 1) group.single() else merge(group) }

    private fun merge(group: List<Issue>): Issue {
        val first = group.first()
        val invoiceIds = group.flatMap(::invoiceIds).distinct().sorted()
        val key = MANY[first.code] ?: REPEATED
        val params =
            buildList<Pair<String, Any?>> {
                add("count" to group.size)
                add("more" to group.size - 1)
                add("first" to first.asText())
                if (invoiceIds.isNotEmpty()) add("invoiceIds" to invoiceIds.joinToString(","))
            }
        val text = Catalog.text(key, params)
        return Issue(first.code, text.english, group.any { it.blocking }, text.params, key.removePrefix(Issue.CATALOG_PREFIX))
    }

    /** Ids in creation order (UUIDv7); a param that is not a list of ids names none. */
    private fun invoiceIds(issue: Issue): List<UUID> =
        listOfNotNull(
            issue.params["invoiceIds"],
            issue.params["invoiceId"],
        ).flatMap { it.split(',') }.mapNotNull { Ids.parseOrNull(it.trim()) }
}
