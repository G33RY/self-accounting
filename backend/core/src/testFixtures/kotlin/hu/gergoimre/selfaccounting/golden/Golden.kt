package hu.gergoimre.selfaccounting.golden

import java.nio.file.Files
import java.nio.file.Path

/**
 * Golden values: results captured from the code before the spring-platform migration
 * (docs/spring-platform-adoption.md §10 step 0), compared byte for byte afterwards.
 *
 * Each artefact is stored twice under the module's `src/test/resources/golden/` (dumps of rows with
 * UUIDv7 keys only canonically, see [verifyCanonical]):
 * - `<name>.json`, the **raw** dump;
 * - `<name>.canonical.json`, the same with every id replaced by an ordinal placeholder (`<id:1>`)
 *   and every `…Hash` value by `<hash>` (a hash covers ids too), so it survives the switch to UUID
 *   keys. Ids are found by key: `id`, `…Id`, `…Ids`, `…_id`, `…_ids`, plus the caller's [verify] `idKeys`.
 *
 * The dump is deterministic JSON: object keys sorted, [BigDecimal] as `toPlainString()` (scale
 * kept, so `152400.00` and `152400.0` differ), enums by name, dates ISO. Objects are walked by
 * their fields; `$`-named and static fields are skipped.
 *
 * `./gradlew test -PgoldenUpdate=true` (re)writes the files; otherwise a difference fails the test.
 */
object Golden {
    private val dir: Path =
        Path.of(
            requireNotNull(System.getProperty("golden.dir")) { "golden.dir is not set (see the Gradle test configuration)" },
        )
    private val update: Boolean = System.getProperty("golden.update").toBoolean()

    /** Verifies [value]'s raw and canonical dumps against `<name>.json` and `<name>.canonical.json`. */
    fun verify(
        name: String,
        value: Any?,
        idKeys: Set<String> = emptySet(),
    ) {
        val node = Dump.node(value)
        check(name, "json", Render.json(node))
        check("$name.canonical", "json", Render.json(Canonical.of(node, idKeys)))
    }

    /**
     * Verifies only `<name>.canonical.json`: for dumps of rows keyed by UUIDv7, whose random bits
     * make the raw ids differ on every run.
     */
    fun verifyCanonical(
        name: String,
        value: Any?,
        idKeys: Set<String> = emptySet(),
    ) = check("$name.canonical", "json", Render.json(Canonical.of(Dump.node(value), idKeys)))

    /** Verifies an already serialised artefact (stored JSON, XML bytes as text) as is, raw only. */
    fun verifyText(
        name: String,
        extension: String,
        text: String,
    ) = check(name, extension, text)

    /** The deterministic JSON dump of [value]. */
    fun json(value: Any?): String = Render.json(Dump.node(value))

    /** [json] with ids replaced by ordinal placeholders. */
    fun canonicalJson(
        value: Any?,
        idKeys: Set<String> = emptySet(),
    ): String = Render.json(Canonical.of(Dump.node(value), idKeys))

    private fun check(
        name: String,
        extension: String,
        actual: String,
    ) {
        val file = dir.resolve("$name.$extension")
        val text = if (actual.endsWith("\n")) actual else "$actual\n"
        if (update) {
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
            return
        }
        if (!Files.exists(file)) throw AssertionError("No golden file $file. Capture it with -PgoldenUpdate=true on the reference code.")
        val expected = Files.readString(file)
        if (expected != text) {
            val e = expected.lines()
            val a = text.lines()
            val at = e.indices.firstOrNull { it >= a.size || e[it] != a[it] } ?: a.size
            throw AssertionError(
                "Golden $name.$extension differs at line ${at + 1}:\n  expected: ${e.getOrNull(at)}\n  actual:   ${a.getOrNull(at)}",
            )
        }
    }
}
