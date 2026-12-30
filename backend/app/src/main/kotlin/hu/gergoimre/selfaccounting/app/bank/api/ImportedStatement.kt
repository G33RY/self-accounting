package hu.gergoimre.selfaccounting.app.bank.api

import hu.gergoimre.selfaccounting.core.time.DateRange
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/** An imported (not blocked) statement of an account. */
data class ImportedStatement(
    val accountId: BankAccountId,
    val importedAt: Instant,
    /** The first booking it holds; null when it has none. */
    val firstBookedAt: LocalDateTime?,
    /** The days the export says it covers (BinX); null when the file does not say (Revolut). */
    val period: DateRange?,
) {
    /**
     * The days this statement vouches for, in [zone]; null for none. An export that names its period
     * covers it, but not past the day before it was imported (a day still running can gain rows). One
     * that does not (Revolut) covers the months from its first booking's to the last one that ended
     * before it was imported: a month counts once a statement taken after it starts on or before its end.
     */
    fun covered(zone: ZoneId): DateRange? {
        val importDay = LocalDate.ofInstant(importedAt, zone)
        val (start, end) =
            when {
                period != null -> {
                    period.start to
                        minOf(checkNotNull(period.end) { "an export's period has an end" }, importDay.minusDays(1))
                }

                firstBookedAt != null -> {
                    YearMonth.from(firstBookedAt).atDay(1) to YearMonth.from(importDay).atDay(1).minusDays(1)
                }

                else -> {
                    return null
                }
            }
        return if (end.isBefore(start)) null else DateRange(start, end)
    }

    companion object {
        /** Whether the [covered] ranges together hold every day of [range]. */
        fun coverEvery(
            covered: List<DateRange>,
            range: DateRange,
        ): Boolean {
            val last = checkNotNull(range.end) { "a statement range has an end" }
            var next = range.start
            for (r in covered.sortedBy { it.start }) {
                if (r.start.isAfter(next)) break
                val end = checkNotNull(r.end) { "a covered range has an end" }
                if (!end.isBefore(next)) next = end.plusDays(1)
                if (next.isAfter(last)) return true
            }
            return next.isAfter(last)
        }
    }
}
