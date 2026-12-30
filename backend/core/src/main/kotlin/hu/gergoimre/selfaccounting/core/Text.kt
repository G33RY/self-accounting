package hu.gergoimre.selfaccounting.core

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.money.MoneyText
import hu.gergoimre.selfaccounting.core.time.Quarter
import java.math.BigDecimal
import java.util.Locale

/**
 * An owner-facing text that is not an [Issue]: a message-catalog [key], named [params], and the
 * [english] rendering (the fallback and what logs show). [MessageCatalog] renders it in a language.
 *
 * Params are language-neutral (plain numbers, ISO dates, codes, names). A param may itself be a
 * text, flattened into [params] under its name; see [MessageCatalog] for that layout.
 */
data class Text(val key: String, val params: Map<String, String> = emptyMap(), val english: String) {
    /** The English rendering, so a Text in a string template reads as today's English text. */
    override fun toString(): String = english
}

/**
 * The word a catalog pattern's `{count|one|other}` shows for [count]: [one] for exactly 1, else
 * [other] ("1 day", "9 days"). English needs no more forms; Hungarian keeps the singular after a
 * number ("9 nap") and so writes plain `{count}`.
 */
fun pluralForm(count: String, one: String, other: String): String = if (count.trim() == "1") one else other

/**
 * The English wording of one catalog entry, `{name}` placeholders included. The key and wording are
 * written as string literals so CatalogCoverageTest can check that `i18n/core_en.properties` holds
 * exactly the same entry; rendering that catalog entry therefore gives exactly [english] filled in.
 */
internal class Template(val key: String, val english: String) {

    fun text(vararg params: Pair<String, Any>): Text = text(params.toList())

    fun text(params: List<Pair<String, Any>>): Text {
        val flat = flatten(params)
        return Text(key, flat, fill(english, flat))
    }

    /**
     * An [Issue] from an `issue.<key>` template. Its code is the key up to the first dot, unless
     * [code] is given (a wrapper wording around another issue keeps that issue's code).
     */
    fun issue(blocking: Boolean, vararg params: Pair<String, Any>, code: String? = null): Issue = issue(blocking, params.toList(), code)

    fun issue(blocking: Boolean, params: List<Pair<String, Any>>, code: String? = null): Issue {
        require(key.startsWith(Issue.CATALOG_PREFIX)) { "Not an issue template: $key" }
        val issueKey = key.removePrefix(Issue.CATALOG_PREFIX)
        val text = text(params)
        return Issue(code ?: issueKey.substringBefore('.'), text.english, blocking, text.params, issueKey)
    }

    companion object {
        private val PLACEHOLDER = Regex("""\{([A-Za-z][A-Za-z0-9_]*)(${MoneyText.FORMAT})?(?:\|([^|{}]*)\|([^|{}]*))?}""")
        private const val FORMAT_GROUP = 2
        private const val ONE_GROUP = 3
        private const val OTHER_GROUP = 4

        /** The language of [Text.english]. */
        private val ENGLISH: Locale = Locale.ENGLISH

        /**
         * Every parameter a catalog pattern names: each `{name}` placeholder, `{name|one|other}` and
         * `{name#format}` included, and the currency parameter of a `{name#money:currency}`.
         */
        fun placeholders(pattern: String): Set<String> =
            PLACEHOLDER
                .findAll(pattern)
                .flatMap { listOfNotNull(it.groupValues[1], MoneyText.currencyParam(it.groupValues[FORMAT_GROUP])) }
                .toSet()

        /**
         * Replaces each `{name}` with [resolve]`(name)`, each `{name#format}` with that value written
         * by [MoneyText] in [locale]'s language, and each `{name|one|other}` with the word
         * [pluralForm] picks for that value; the substitution is literal.
         */
        fun substitute(pattern: String, locale: Locale, resolve: (String) -> String): String =
            PLACEHOLDER.replace(pattern) { m ->
                val value = resolve(m.groupValues[1])
                val format = m.groupValues[FORMAT_GROUP]
                when {
                    m.groups[ONE_GROUP] != null -> pluralForm(value, m.groupValues[ONE_GROUP], m.groupValues[OTHER_GROUP])
                    format.isNotEmpty() -> MoneyText.format(format, value, locale, resolve)
                    else -> value
                }
            }

        private fun fill(pattern: String, params: Map<String, String>): String = substitute(pattern, ENGLISH) { name ->
            requireNotNull(params[name]) { "No value for {$name} in '$pattern'" }
        }

        private fun flatten(params: List<Pair<String, Any>>): Map<String, String> = buildMap {
            for ((name, value) in params) {
                require(name.isNotEmpty() && name.first().isLetter() && name.all { it.isLetterOrDigit() || it == '_' } && name != "key") {
                    "Bad param name '$name'"
                }
                when (value) {
                    is Text -> putNested(name, value)
                    is TextList -> {
                        put(name, value.items.joinToString(TextList.SEPARATOR) { it.english })
                        value.items.forEachIndexed { i, item -> putNested("$name.$i", item) }
                    }
                    is BigDecimal -> put(name, value.toPlainString())
                    is Money -> put(name, value.amount.toPlainString())
                    // As its period, which every screen writes the language's way ("Q1 2027", "2027. I. negyedév").
                    is Quarter -> put(name, "${value.firstDay}..${value.lastDay}")
                    else -> put(name, value.toString())
                }
            }
        }

        private fun MutableMap<String, String>.putNested(prefix: String, text: Text) {
            put(prefix, text.english)
            put("$prefix.key", text.key)
            text.params.forEach { (k, v) -> put("$prefix.$k", v) }
        }
    }
}

/** Several texts in one param, rendered one by one and joined with [SEPARATOR]. */
internal data class TextList(val items: List<Text>) {
    companion object {
        const val SEPARATOR = "; "
    }
}
