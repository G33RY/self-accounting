package hu.gergoimre.selfaccounting.app.platform.i18n

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.MoneyText
import hu.gergoimre.selfaccounting.core.pluralForm
import org.slf4j.LoggerFactory
import org.springframework.context.NoSuchMessageException
import org.springframework.context.i18n.LocaleContextHolder
import org.springframework.context.support.ResourceBundleMessageSource
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.temporal.TemporalAccessor
import java.util.Locale

/** The languages of the owner-facing texts; English is the default. */
enum class Language(
    val tag: String,
) {
    EN("en"),
    HU("hu"),
    ;

    val locale: Locale get() = Locale.forLanguageTag(tag)

    companion object {
        val DEFAULT = EN

        fun of(tag: String?): Language? = entries.firstOrNull { it.tag.equals(tag?.trim(), ignoreCase = true) }

        /** The supported language of [locale], or the default. */
        fun of(locale: Locale?): Language = of(locale?.language) ?: DEFAULT
    }
}

/**
 * The message catalogs: `messages_<lang>.properties` (the app's texts) and
 * `i18n/core_<lang>.properties` (core's issues, signals, checks). A text is a key with `{name}`
 * placeholders and named parameters. Placeholders are replaced literally, without
 * java.text.MessageFormat, so quotes and apostrophes in the catalogs are plain text.
 *
 * `{name@prefix}` renders the catalog entry `prefix.<value of name>` in the same language, so a
 * parameter stays language-neutral (an enum name, say) while the text shows its translation, e.g.
 * `{kind@filing.kind}` with kind = VAT_RETURN shows `filing.kind.VAT_RETURN`. `{name#num}` shows a
 * plain decimal with the language's grouping and decimal separators (39,690.5 / 39 690,5);
 * `{name#huf}`, `{name#thousandHuf}` and `{name#money:currency}` show an amount the way the screens
 * do ([MoneyText]).
 * `{name|one|other}` shows the word [pluralForm] picks for the value ("{days} {days|day|days}").
 */
object Catalog {
    val BASENAMES = listOf("messages", "i18n/core")

    val source: ResourceBundleMessageSource =
        ResourceBundleMessageSource().apply {
            BASENAMES.forEach { addBasenames(it) }
            setDefaultEncoding(Charsets.UTF_8.name())
            setFallbackToSystemLocale(false)
            setDefaultLocale(Language.DEFAULT.locale)
            // Without arguments the entries are returned as they are: no MessageFormat, so ' stays '.
            setAlwaysUseMessageFormat(false)
        }

    private val PLACEHOLDER = Regex("\\{([A-Za-z][A-Za-z0-9_]*)(?:@([A-Za-z0-9_.]+))?(${MoneyText.FORMAT})?(?:\\|([^|{}]*)\\|([^|{}]*))?}")
    private const val NAME_GROUP = 1
    private const val PREFIX_GROUP = 2
    private const val FORMAT_GROUP = 3
    private const val ONE_GROUP = 4
    private const val OTHER_GROUP = 5

    /** Throws [NoSuchMessageException] for a key missing from the catalogs. */
    fun render(
        key: String,
        params: Map<String, String>,
        language: Language,
    ): String {
        val template = source.getMessage(key, null, language.locale)
        return substitute(template, StoredParams.upgraded(template, params), language)
    }

    /**
     * A new text: [key] with [params], rendered once in English for the stored fallback. A [Text]
     * (or a list of texts) as a param is nested the way core nests them: `p` holds its English,
     * `p.key` its key and `p.<name>` its params; a list holds each item under `p.<i>`.
     */
    fun text(
        key: String,
        vararg params: Pair<String, Any?>,
    ): Text = text(key, params.asList())

    /** [text] with its parameters as a list, for callers that assemble them (e.g. a filing's label and more). */
    fun text(
        key: String,
        params: List<Pair<String, Any?>>,
    ): Text = text(key, NestedParams.flatten(params))

    internal const val LIST_SEPARATOR = "; "

    fun text(
        key: String,
        params: Map<String, String>,
    ): Text = Text(key, params, render(key, params, Language.EN))

    private fun substitute(
        template: String,
        params: Map<String, String>,
        language: Language,
    ): String =
        PLACEHOLDER.replace(template) { m ->
            val name = m.groupValues[NAME_GROUP]
            nested(name, params, language)?.let { return@replace it }
            if ("$name.0.key" in params) {
                return@replace generateSequence(0) { it + 1 }
                    .map { nested("$name.$it", params, language) }
                    .takeWhile { it != null }
                    .filterNotNull()
                    .joinToString(LIST_SEPARATOR)
            }
            val value = params[name] ?: return@replace m.value
            val prefix = m.groupValues[PREFIX_GROUP]
            when {
                m.groups[ONE_GROUP] != null -> {
                    pluralForm(value, m.groupValues[ONE_GROUP], m.groupValues[OTHER_GROUP])
                }

                value.isEmpty() -> {
                    value
                }

                prefix.isNotEmpty() -> {
                    lookupWith("$prefix.$value", emptyMap(), language) ?: value
                }

                m.groupValues[FORMAT_GROUP].isNotEmpty() -> {
                    MoneyText.format(
                        m.groupValues[FORMAT_GROUP],
                        value,
                        language.locale,
                    ) { params[it] }
                }

                else -> {
                    value
                }
            }
        }

    /** The text nested under [prefix] in [language]; its stored English when the catalogs lack its key. */
    private fun nested(
        prefix: String,
        params: Map<String, String>,
        language: Language,
    ): String? {
        val key = params["$prefix.key"] ?: return null
        val own = params.filterKeys { it.startsWith("$prefix.") && it != "$prefix.key" }.mapKeys { it.key.removePrefix("$prefix.") }
        return lookupWith(key, own, language) ?: params[prefix].orEmpty()
    }

    /**
     * [key] rendered with [params]; null when the catalogs have no such entry, e.g. a looked-up word for
     * a value only Claude used, which is then shown as it is.
     */
    private fun lookupWith(
        key: String,
        params: Map<String, String>,
        language: Language,
    ): String? =
        try {
            render(key, params, language)
        } catch (_: NoSuchMessageException) {
            null
        }

    /** The parameters a catalog entry names (without the `@prefix` part), the currency of a `#money:` amount included. */
    fun placeholders(template: String): Set<String> =
        PLACEHOLDER
            .findAll(template)
            .flatMap { listOfNotNull(it.groupValues[NAME_GROUP], MoneyText.currencyParam(it.groupValues[FORMAT_GROUP])) }
            .toSet()

    /** Language-neutral parameter values: plain decimals, ISO dates, enum names, names as they are. */
    fun param(value: Any?): String =
        when (value) {
            null -> ""
            is BigDecimal -> value.stripTrailingZeros().toPlainString()
            is Money -> param(value.amount)
            is Enum<*> -> value.name
            is TemporalAccessor -> value.toString()
            else -> value.toString()
        }
}

/** Whether the catalogs have [key], for texts whose key is built from stored data. */
fun Catalog.has(key: String): Boolean = source.getMessage(key, null, null, Language.DEFAULT.locale) != null

/**
 * A text's parameters as stored: a [Text] (or a list of texts) as a param is nested the way core
 * nests them: `p` holds its English, `p.key` its key and `p.<name>` its params; a list holds each item
 * under `p.<i>`. Any other value is [Catalog.param].
 */
private object NestedParams {
    fun flatten(params: List<Pair<String, Any?>>): Map<String, String> =
        buildMap {
            for ((name, value) in params) {
                when {
                    value is Text -> {
                        nest(name, value)
                    }

                    value is List<*> && value.isNotEmpty() && value.all { it is Text } -> {
                        val items = value.map { it as Text }
                        put(name, items.joinToString(Catalog.LIST_SEPARATOR) { it.english })
                        items.forEachIndexed { i, item -> nest("$name.$i", item) }
                    }

                    else -> {
                        put(name, Catalog.param(value))
                    }
                }
            }
        }

    private fun MutableMap<String, String>.nest(
        prefix: String,
        text: Text,
    ) {
        put(prefix, text.english)
        put("$prefix.key", text.key)
        text.params.forEach { (k, v) -> put("$prefix.$k", v) }
    }
}

/** Where the owner's language setting is kept (the settings module). */
interface OwnerLanguageStore {
    /** The stored language tag; null when the owner never chose one. */
    fun ownerLanguage(): String?

    fun setOwnerLanguage(tag: String)
}

/**
 * Renders owner-facing texts in the right language: the request's Accept-Language on the API
 * ([forRequest]), the owner's language setting on Telegram and in reminders ([forOwner]).
 */
@Component
class Messages(
    private val settings: OwnerLanguageStore,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** The owner's language for Telegram messages, buttons and reminders. */
    var ownerLanguage: Language
        get() = Language.of(settings.ownerLanguage()) ?: Language.DEFAULT
        set(value) = settings.setOwnerLanguage(value.tag)

    /** [text] in the owner's language, its dates written as the web app writes them ([OwnerDates]). */
    fun forOwner(text: Text): String = ownerLanguage.let { OwnerDates.formatIn(render(text, it), it) }

    fun forOwner(
        key: String,
        vararg params: Pair<String, Any?>,
    ): String = forOwner(Catalog.text(key, *params))

    fun forOwner(
        key: String,
        params: List<Pair<String, Any?>>,
    ): String = forOwner(Catalog.text(key, params))

    fun forRequest(text: Text): String = render(text, Language.of(LocaleContextHolder.getLocale()))

    /** [text] in [language]; its stored English when it has no key (stored before keys) or the catalogs no longer have it. */
    fun render(
        text: Text,
        language: Language,
    ): String =
        if (text.key.isEmpty()) {
            text.english
        } else {
            try {
                Catalog.render(text.key, text.params, language)
            } catch (e: NoSuchMessageException) {
                // A text stored by an older version whose key was since removed: its English rendering still reads correctly.
                log.warn("No catalog entry for {}: {}", text.key, e.message)
                text.english
            }
        }
}
