package hu.gergoimre.selfaccounting.core

import hu.gergoimre.selfaccounting.core.signals.Signal
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.io.StringReader
import java.util.Locale
import java.util.Properties

/** The shipped message catalogs, read from the classpath as the app reads them. */
object Catalogs {
    val en: MessageCatalog = MessageCatalog.parse(text(MessageCatalog.ENGLISH), Locale.ENGLISH)
    val hu: MessageCatalog = MessageCatalog.parse(text(MessageCatalog.HUNGARIAN), Locale.forLanguageTag("hu"))

    /** A catalog's raw entries, patterns unfilled. */
    fun entries(path: String): Map<String, String> {
        val loaded = Properties().apply { load(StringReader(text(path))) }
        return loaded.stringPropertyNames().associateWith { loaded.getProperty(it) }
    }

    private fun text(path: String): String =
        requireNotNull(Catalogs::class.java.classLoader.getResource(path)) { "No catalog resource $path" }.readText(Charsets.UTF_8)
}

private val UNFILLED = Regex("""\{[A-Za-z][A-Za-z0-9_.]*}""")

private fun checkedHungarian(
    english: String,
    renderedEnglish: String,
    hungarian: String,
): String {
    renderedEnglish shouldBe english
    UNFILLED.find(hungarian)?.value.orEmpty() shouldBe ""
    hungarian shouldNotContain "{"
    return hungarian
}

/** Checks that the English catalog renders exactly [Issue.message], and returns the Hungarian rendering. */
fun Issue.hu(): String = checkedHungarian(message, Catalogs.en.render(this), Catalogs.hu.render(this))

/** Checks that the English catalog renders exactly [Signal.message], and returns the Hungarian rendering. */
fun Signal.hu(): String = checkedHungarian(message, Catalogs.en.render(this), Catalogs.hu.render(this))

/** Checks that the English catalog renders exactly [Text.english], and returns the Hungarian rendering. */
fun Text.hu(): String = checkedHungarian(english, Catalogs.en.render(this), Catalogs.hu.render(this))
