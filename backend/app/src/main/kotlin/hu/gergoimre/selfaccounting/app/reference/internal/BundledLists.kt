package hu.gergoimre.selfaccounting.app.reference.internal

import java.time.LocalDate

/**
 * The classification files bundled under `resources/reference/`, generated from KSH's own downloads
 * (each file's header names its source). A new edition is a new file and new constants here.
 */
internal object BundledLists {
    private const val ACTIVITY_EDITION = "TEÁOR'25"
    private val ACTIVITY_IN_FORCE: LocalDate = LocalDate.of(2025, 1, 1)
    private const val ACTIVITY_SOURCE = "KSH, TEÁOR'25 struktúra, https://www.ksh.hu/osztalyozasok_teaor25"
    private const val ACTIVITY_FILE = "reference/teaor25.tsv"

    private const val SETTLEMENT_EDITION = "KSH Helységnévtár"
    private val SETTLEMENTS_AS_OF: LocalDate = LocalDate.of(2026, 1, 1)
    private const val SETTLEMENT_SOURCE = "KSH Helységnévtár 2026, https://www.ksh.hu/docs/helysegnevtar/hnt_letoltes_2026.xlsx"
    private val SETTLEMENT_FILE = "reference/settlements-$SETTLEMENTS_AS_OF.tsv"

    private const val ACTIVITY_COLUMNS = 3
    private const val SETTLEMENT_COLUMNS = 3

    val ACTIVITY_CODES_LINK = ListLink("/api/v1/reference/activity-codes", ACTIVITY_EDITION, ACTIVITY_IN_FORCE, ACTIVITY_SOURCE)
    val SETTLEMENTS_LINK = ListLink("/api/v1/reference/settlements", SETTLEMENT_EDITION, SETTLEMENTS_AS_OF, SETTLEMENT_SOURCE)

    fun activityCodes(): ActivityCodes =
        ActivityCodes(
            edition = ACTIVITY_EDITION,
            asOf = ACTIVITY_IN_FORCE,
            source = ACTIVITY_SOURCE,
            items = rows(ACTIVITY_FILE, ACTIVITY_COLUMNS).map { (code, hu, en) -> ActivityCode(code, hu, en) },
        )

    fun settlements(): Settlements =
        Settlements(
            edition = SETTLEMENT_EDITION,
            asOf = SETTLEMENTS_AS_OF,
            source = SETTLEMENT_SOURCE,
            items = rows(SETTLEMENT_FILE, SETTLEMENT_COLUMNS).map { (code, name, county) -> Settlement(code, name, county) },
        )

    /** The tab-separated rows of a bundled file, without its `#` header; a malformed row stops the start. */
    private fun rows(
        path: String,
        columns: Int,
    ): List<List<String>> {
        val stream = checkNotNull(BundledLists::class.java.classLoader.getResourceAsStream(path)) { "Bundled list $path is missing" }
        return stream.bufferedReader(Charsets.UTF_8).use { reader ->
            reader
                .lineSequence()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .map { line -> line.split('\t').also { check(it.size == columns) { "Bundled list $path has a malformed row: $line" } } }
                .toList()
        }
    }
}
