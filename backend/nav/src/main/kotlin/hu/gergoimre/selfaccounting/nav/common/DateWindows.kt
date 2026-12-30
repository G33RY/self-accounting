package hu.gergoimre.selfaccounting.nav.common

import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * NAV rejects date-range queries wider than 35 days (BAD_QUERY_PARAM_RANGE_EXCEEDED for queryInvoiceDigest,
 * the same limit for eÁFA's list queries). These split a longer range into consecutive windows that
 * each stay inside the limit, without gaps or overlaps.
 */
object DateWindows {
    /** Each window spans at most 35 calendar days, both ends included. */
    const val MAX_DAYS: Long = 35

    fun split(
        from: LocalDate,
        to: LocalDate,
    ): List<Pair<LocalDate, LocalDate>> {
        require(!to.isBefore(from)) { "range end $to is before its start $from" }
        val windows = mutableListOf<Pair<LocalDate, LocalDate>>()
        var start = from
        while (!start.isAfter(to)) {
            val end = minOf(start.plusDays(MAX_DAYS - 1), to)
            windows += start to end
            start = end.plusDays(1)
        }
        return windows
    }

    /** Timestamp windows of at most 35 days; consecutive windows share their boundary instant. */
    fun split(
        from: Instant,
        to: Instant,
    ): List<Pair<Instant, Instant>> {
        require(!to.isBefore(from)) { "range end $to is before its start $from" }
        val max = Duration.ofDays(MAX_DAYS)
        val windows = mutableListOf<Pair<Instant, Instant>>()
        var start = from
        do {
            val end = minOf(start.plus(max), to)
            windows += start to end
            start = end
        } while (start.isBefore(to))
        return windows
    }
}
