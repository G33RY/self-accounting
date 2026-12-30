package hu.gergoimre.selfaccounting.core

/**
 * A problem found while computing or importing. A [blocking] issue means no filing may be built from
 * the result until a person resolves it; a non-blocking one is shown for review.
 *
 * [code] is what callers store and match on. [message] is the English text (logs, fallback); the
 * owner sees the catalog entry `issue.<key>` rendered with [params] (see [MessageCatalog]). [key]
 * differs from [code] only when one code has differently worded variants, e.g.
 * `PARTNER_COUNTRY_UNKNOWN.supplier` and `PARTNER_COUNTRY_UNKNOWN.customer`.
 */
data class Issue(
    val code: String,
    val message: String,
    val blocking: Boolean,
    val params: Map<String, String> = emptyMap(),
    val key: String = code,
) {
    /** This issue as a [Text], to nest it in another text (e.g. "the engine stopped: {issues}"). */
    fun asText(): Text = Text("$CATALOG_PREFIX$key", params, message)

    companion object {
        const val CATALOG_PREFIX = "issue."
    }
}
