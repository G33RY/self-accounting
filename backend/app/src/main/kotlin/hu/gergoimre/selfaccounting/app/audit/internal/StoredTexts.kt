package hu.gergoimre.selfaccounting.app.audit.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.Language
import hu.gergoimre.selfaccounting.app.platform.i18n.has
import hu.gergoimre.selfaccounting.core.Text

/**
 * Details that are texts the app wrote, read in the reader's language: stored as their catalog key and
 * params ([hu.gergoimre.selfaccounting.app.audit.api.AuditLog.text]), or, in entries before 2026-12-30,
 * a hand-made draft's reason as its English words. Nothing stored is rewritten.
 */
internal object StoredTexts {
    private const val REASON = "reason"
    private val STORED_TEXT = setOf("key", "params")
    private val WITHOUT_PARAMS = listOf("manualDraft.extractionNotConfigured", "manualDraft.ownerSaysInvoice")
    private val ATTEMPTS = Regex("""reading it failed (\d+) times?""")
    private val TYPE = Regex("""the reader cannot read (.+) files""")

    /** [value] of detail [key] as a catalog text; null when it is none (a code, a number, the owner's own words). */
    fun of(
        key: String,
        value: Any?,
    ): Text? =
        when {
            value is Map<*, *> && value.keys == STORED_TEXT -> stored(value)
            key == REASON && value is String -> oldReason(value)
            else -> null
        }

    private fun stored(value: Map<*, *>): Text? {
        val key = value["key"].toString()
        val params = (value["params"] as? Map<*, *>).orEmpty().entries.associate { (k, v) -> k.toString() to v.toString() }
        return if (Catalog.has(key)) Catalog.text(key, params) else null
    }

    private fun oldReason(english: String): Text? {
        WITHOUT_PARAMS.firstOrNull { Catalog.render(it, emptyMap(), Language.EN) == english }?.let { return Catalog.text(it) }
        ATTEMPTS.matchEntire(english)?.let { return Catalog.text("manualDraft.extractionFailed", "attempts" to it.groupValues[1].toInt()) }
        TYPE.matchEntire(english)?.let { return Catalog.text("manualDraft.unreadableType", "type" to it.groupValues[1]) }
        return null
    }
}
