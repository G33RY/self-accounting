package hu.gergoimre.selfaccounting.app.platform.i18n

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * A rendered text with its ISO dates written the way the web app writes them (frontend
 * `lib/format.ts` `formatDatesIn`), for the texts that reach the owner outside the web app: Telegram
 * messages and reminders. A day reads "20 December 2026" / "2026. december 20.", a period
 * "2026-10-01..2026-12-31" reads as its month, quarter or year when it is a whole one and as its two days
 * otherwise, a month "2026-11" reads "November 2026" / "2026. november", and a Budapest wall time
 * "2026-12-29T08:00" reads "29 December 2026 at 08:00". A month joined to a hyphen or a word (an invoice
 * number such as "SZ-2026-11") is not a month and stays as it is.
 */
internal object OwnerDates {
    private val WALL_TIME = Regex("""\b(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2})(?::\d{2}(?:\.\d+)?)?\b(\.?)""")
    private val PERIOD = Regex("""\b(\d{4}-\d{2}-\d{2})\.\.(\d{4}-\d{2}-\d{2})\b(\.?)""")
    private val DAY = Regex("""(?<![\w-])(\d{4}-\d{2}-\d{2})(?![\w-])(\.?)""")
    private val MONTH = Regex("""(?<![\w-])(\d{4}-(?:0[1-9]|1[0-2]))(?![\w-])(\.?)""")
    private const val MONTHS_PER_QUARTER = 3
    private const val MONTHS_PER_YEAR = 12

    private class Formats(
        val day: DateTimeFormatter,
        val month: DateTimeFormatter,
        val wallTime: DateTimeFormatter,
    )

    private val formats =
        mapOf(
            Language.EN to
                Locale.forLanguageTag("en-GB").let {
                    Formats(
                        DateTimeFormatter.ofPattern("d MMMM uuuu", it),
                        DateTimeFormatter.ofPattern("MMMM uuuu", it),
                        DateTimeFormatter.ofPattern("d MMMM uuuu 'at' HH:mm", it),
                    )
                },
            Language.HU to
                Locale.forLanguageTag("hu-HU").let {
                    Formats(
                        DateTimeFormatter.ofPattern("uuuu. MMMM d.", it),
                        DateTimeFormatter.ofPattern("uuuu. MMMM", it),
                        DateTimeFormatter.ofPattern("uuuu. MMMM d. HH:mm", it),
                    )
                },
        )

    fun formatIn(
        text: String,
        language: Language,
    ): String {
        val f = formats.getValue(language)
        return text
            .replaceDates(WALL_TIME) { m -> wallTime(m.groupValues[1], m.groupValues[2])?.format(f.wallTime) }
            .replaceDates(PERIOD) { m -> period(day(m.groupValues[1]), day(m.groupValues[2]), f, language) }
            .replaceDates(DAY) { m -> day(m.groupValues[1])?.format(f.day) }
            .replaceDates(MONTH) { m -> month(m.groupValues[1])?.format(f.month) }
    }

    /**
     * Each match of [pattern] replaced with [format]'s text, or left as it is when it is no real date. The
     * pattern's last group is a full stop after the date, dropped when the written date already ends in one.
     */
    private fun String.replaceDates(
        pattern: Regex,
        format: (MatchResult) -> String?,
    ): String =
        pattern.replace(this) { m ->
            val written = format(m) ?: return@replace m.value
            val stop = m.groupValues.last()
            if (written.endsWith(".")) written else written + stop
        }

    private fun period(
        start: LocalDate?,
        end: LocalDate?,
        f: Formats,
        language: Language,
    ): String? {
        if (start == null || end == null) return null
        val wholeMonths = start.dayOfMonth == 1 && end.plusDays(1).dayOfMonth == 1 && start.year == end.year
        val months = end.monthValue - start.monthValue + 1
        return when {
            wholeMonths && months == 1 -> {
                start.format(f.month)
            }

            wholeMonths && months == MONTHS_PER_QUARTER && (start.monthValue - 1) % MONTHS_PER_QUARTER == 0 -> {
                val quarter = (start.monthValue - 1) / MONTHS_PER_QUARTER + 1
                Catalog.render("date.quarter.$quarter", mapOf("year" to "${start.year}"), language)
            }

            wholeMonths && months == MONTHS_PER_YEAR -> {
                "${start.year}"
            }

            else -> {
                "${start.format(f.day)} – ${end.format(f.day)}"
            }
        }
    }

    private fun day(iso: String): LocalDate? =
        try {
            LocalDate.parse(iso)
        } catch (_: DateTimeParseException) {
            null
        }

    private fun month(iso: String): YearMonth? =
        try {
            YearMonth.parse(iso)
        } catch (_: DateTimeParseException) {
            null
        }

    private fun wallTime(
        day: String,
        time: String,
    ): LocalDateTime? =
        try {
            LocalDateTime.parse("${day}T$time")
        } catch (_: DateTimeParseException) {
            null
        }
}
