package hu.gergoimre.selfaccounting.core

import hu.gergoimre.selfaccounting.core.money.MoneyText
import hu.gergoimre.selfaccounting.core.signals.Signal
import java.io.StringReader
import java.util.Locale
import java.util.Properties

/**
 * Renders core's owner-facing texts in one language. The catalogs are the classpath resources
 * [ENGLISH] and [HUNGARIAN] (UTF-8 `.properties`, the same keys in both); the caller reads one and
 * passes its content to [parse], so this class does no I/O.
 *
 * Keys: `issue.<Issue.key>`, `signal.<Signal.key>`, `check.<CheckResult.id>.title`, and the
 * [Text.key] of every other text. Placeholders are `{name}`, `{name|one|other}` for a word that
 * follows a count ([pluralForm]), or `{name#format}` for a number or an amount ([MoneyText]), written
 * in [locale]'s language. They are replaced literally (no MessageFormat), so quotes and
 * apostrophes in a pattern are plain characters.
 *
 * A param can be a nested text. For a text nested under the name `p`, the params hold `p` (its
 * English rendering), `p.key` (its catalog key) and `p.<name>` for each of its own params. A list
 * of texts under `p` holds `p` (the English items joined with "; ") and each item `i` under the
 * prefix `p.<i>`. A renderer that ignores nesting and substitutes `p` gets English for that part.
 */
class MessageCatalog(
    private val entries: Map<String, String>,
    private val locale: Locale,
) {
    val keys: Set<String> get() = entries.keys

    fun render(text: Text): String = render(text.key, text.params, text.english)

    fun render(issue: Issue): String = render(Issue.CATALOG_PREFIX + issue.key, issue.params, issue.message)

    fun render(signal: Signal): String = render(Signal.CATALOG_PREFIX + signal.key, signal.params, signal.message)

    /** The catalog entry [key] filled with [params]; [fallback] when the catalog has no such key. */
    fun render(
        key: String,
        params: Map<String, String>,
        fallback: String,
    ): String {
        val pattern = entries[key] ?: return fallback
        return Template.substitute(pattern, locale) { name -> value(name, params) }
    }

    private fun value(
        name: String,
        params: Map<String, String>,
    ): String {
        nested(name, params)?.let { return it }
        if ("$name.0.key" in params) {
            return generateSequence(0) { it + 1 }
                .map { nested("$name.$it", params) }
                .takeWhile { it != null }
                .filterNotNull()
                .joinToString(TextList.SEPARATOR)
        }
        // A pattern naming a param the text lacks shows the placeholder rather than failing the page.
        return params[name] ?: "{$name}"
    }

    private fun nested(
        prefix: String,
        params: Map<String, String>,
    ): String? {
        val key = params["$prefix.key"] ?: return null
        val own = params.filterKeys { it.startsWith("$prefix.") && it != "$prefix.key" }.mapKeys { it.key.removePrefix("$prefix.") }
        return render(key, own, params[prefix].orEmpty())
    }

    companion object {
        const val ENGLISH = "i18n/core_en.properties"
        const val HUNGARIAN = "i18n/core_hu.properties"

        /** Reads a catalog of [locale]'s language from the text of a `.properties` file. */
        fun parse(
            properties: String,
            locale: Locale,
        ): MessageCatalog {
            val loaded = Properties().apply { load(StringReader(properties)) }
            return MessageCatalog(loaded.stringPropertyNames().associateWith { loaded.getProperty(it) }, locale)
        }
    }
}
