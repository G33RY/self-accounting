package hu.gergoimre.selfaccounting.core

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The message catalogs against the source: every text core can produce comes from a
 * `Template("key", "english")` literal in `src/main/kotlin`, so scanning those literals lists every
 * key core can produce, and the English catalog must hold exactly them, worded exactly the same.
 */
class CatalogCoverageTest {
    private val mainSources = File("src/main/kotlin")
    private val en = Catalogs.entries(MessageCatalog.ENGLISH)
    private val hu = Catalogs.entries(MessageCatalog.HUNGARIAN)
    private val literal = Regex(""""((?:[^"\\]|\\.)*)"""")

    @Test
    fun `the English catalog holds exactly the templates in the source, worded the same`() {
        val templates = scanTemplates()

        templates.problems.shouldBeEmpty()
        (templates.entries.keys - en.keys).sorted() shouldBe emptyList()
        (en.keys - templates.entries.keys).sorted() shouldBe emptyList()
        templates.entries
            .filter { (key, english) -> en[key] != english }
            .keys
            .sorted() shouldBe emptyList()
    }

    @Test
    fun `the Hungarian catalog has the same keys and placeholders, and no blank entry`() {
        (en.keys - hu.keys).sorted() shouldBe emptyList()
        (hu.keys - en.keys).sorted() shouldBe emptyList()
        hu.filterValues { it.isBlank() }.keys.sorted() shouldBe emptyList()
        en.keys.filter { Template.placeholders(en.getValue(it)) != Template.placeholders(hu.getValue(it)) }.sorted() shouldBe emptyList()
    }

    @Test
    fun `catalog files hold no escapes, so every entry is read literally`() {
        for (path in listOf(MessageCatalog.ENGLISH, MessageCatalog.HUNGARIAN)) {
            val raw = File("src/main/resources/$path").readText(Charsets.UTF_8)
            raw.lines().filter { '\\' in it }.shouldBeEmpty()
        }
    }

    @Test
    fun `no owner-facing text is built outside a Template`() {
        val bypass = Regex("""\b(Issue|Text|Signal)\(|\.copy\([^)]*\b(message|english|key)\s*=""")
        val found =
            mainSources
                .walkTopDown()
                .filter { it.extension == "kt" }
                .flatMap { file ->
                    val relative = file.relativeTo(mainSources).invariantSeparatorsPath
                    file
                        .readLines()
                        .withIndex()
                        .filter { (_, line) -> !line.trimStart().startsWith("*") && !line.trimStart().startsWith("//") }
                        .flatMap { (i, line) ->
                            bypass.findAll(line).map { "${relative.substringAfterLast('/')}:${it.value}" to "$relative:${i + 1}" }
                        }
                }.toList()

        // The constructors themselves: Text and Issue declared and built from a Template, Issue.asText,
        // and the one Signal helper in Signals.kt that every signal goes through.
        val allowed =
            mapOf(
                "Text.kt:Text(" to 2,
                "Text.kt:Issue(" to 1,
                "Issue.kt:Issue(" to 1,
                "Issue.kt:Text(" to 1,
                "Signals.kt:Signal(" to 2,
            )
        val counts = found.groupingBy { it.first }.eachCount()
        val unexpected = found.filter { (site, _) -> counts.getValue(site) > (allowed[site] ?: 0) }.map { it.second }
        unexpected.shouldBeEmpty()
    }

    private class Scan(
        val entries: Map<String, String>,
        val problems: List<String>,
    )

    /** Every `Template("key", "english" + "more")` in the main sources, its arguments string literals. */
    private fun scanTemplates(): Scan {
        val entries = mutableMapOf<String, String>()
        val problems = mutableListOf<String>()
        val calls =
            mainSources
                .walkTopDown()
                .filter { it.extension == "kt" }
                .sortedBy { it.path }
                .flatMap(::templateCalls)
        for ((where, read) in calls) {
            when (read) {
                is TemplateCall.Problem -> {
                    problems += "$where: ${read.message}"
                }

                is TemplateCall.Entry -> {
                    if ('$' in read.english ||
                        '\\' in read.english
                    ) {
                        problems += "$where: ${read.key} wording has a \$ template or an escape"
                    }
                    val previous = entries.put(read.key, read.english)
                    if (previous != null && previous != read.english) problems += "$where: ${read.key} is worded differently elsewhere"
                }
            }
        }
        return Scan(entries, problems)
    }

    /** Each `Template(` call of [file] but the class declaration, with its "File.kt:line". */
    private fun templateCalls(file: File): List<Pair<String, TemplateCall>> {
        val src = file.readText(Charsets.UTF_8)
        return Regex("""\bTemplate\(""")
            .findAll(src)
            .filterNot { src.substring(0, it.range.first).endsWith("class ") }
            .map { call ->
                val where = "${file.name}:${src.substring(0, call.range.first).count { it == '\n' } + 1}"
                where to readTemplateCall(src, call.range.last + 1)
            }.toList()
    }

    private sealed interface TemplateCall {
        class Entry(
            val key: String,
            val english: String,
        ) : TemplateCall

        class Problem(
            val message: String,
        ) : TemplateCall
    }

    /** The key and English wording of the `Template(` call whose arguments start at [from]. */
    private fun readTemplateCall(
        src: String,
        from: Int,
    ): TemplateCall {
        var i = skipSpace(src, from)
        val key = literal.matchAt(src, i) ?: return TemplateCall.Problem("key is not a string literal")
        i = skipSpace(src, key.range.last + 1)
        if (src[i] != ',') return TemplateCall.Problem("${key.groupValues[1]} has no English wording after the key")
        val english =
            readConcatenation(src, skipSpace(src, i + 1))
                ?: return TemplateCall.Problem("${key.groupValues[1]} English wording is not a string literal")
        return TemplateCall.Entry(key.groupValues[1], english)
    }

    /** The string literals `"a" + "b" + ...` starting at [from], joined; null when a part is not a string literal. */
    private fun readConcatenation(
        src: String,
        from: Int,
    ): String? {
        val parts = mutableListOf<String>()
        var i = from
        do {
            val part = literal.matchAt(src, i) ?: return null
            parts += part.groupValues[1]
            i = skipSpace(src, part.range.last + 1)
            val more = src[i] == '+'
            if (more) i = skipSpace(src, i + 1)
        } while (more)
        return parts.joinToString("")
    }

    private fun skipSpace(
        src: String,
        from: Int,
    ): Int {
        var i = from
        while (i < src.length && src[i].isWhitespace()) i++
        return i
    }
}
