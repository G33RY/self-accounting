package hu.gergoimre.selfaccounting.core.time

import java.time.LocalDate
import java.time.Month
import java.time.Year
import java.time.YearMonth

/** 31 December of [year]. */
fun lastDayOfYear(year: Int): LocalDate = Year.of(year).atMonth(Month.DECEMBER).atEndOfMonth()

/** A calendar quarter, e.g. 2027 Q1. */
data class Quarter(
    val year: Int,
    val number: Int,
) : Comparable<Quarter> {
    init {
        require(number in 1..QUARTERS_PER_YEAR) { "Quarter number must be 1..4, was $number" }
    }

    val firstMonth: YearMonth get() = YearMonth.of(year, (number - 1) * MONTHS_PER_QUARTER + 1)
    val months: List<YearMonth> get() = (0L..2L).map { firstMonth.plusMonths(it) }
    val firstDay: LocalDate get() = firstMonth.atDay(1)
    val lastDay: LocalDate get() = months.last().atEndOfMonth()

    fun contains(date: LocalDate): Boolean = !date.isBefore(firstDay) && !date.isAfter(lastDay)

    fun previous(): Quarter = if (number == 1) Quarter(year - 1, QUARTERS_PER_YEAR) else Quarter(year, number - 1)

    fun next(): Quarter = if (number == QUARTERS_PER_YEAR) Quarter(year + 1, 1) else Quarter(year, number + 1)

    override fun compareTo(other: Quarter): Int = compareValuesBy(this, other, Quarter::year, Quarter::number)

    override fun toString(): String = "$year Q$number"

    companion object {
        private const val QUARTERS_PER_YEAR = 4
        private const val MONTHS_PER_QUARTER = 3

        /** The four quarters of [year], in order. */
        fun allOf(year: Int): List<Quarter> = (1..QUARTERS_PER_YEAR).map { Quarter(year, it) }

        fun of(date: LocalDate): Quarter = of(YearMonth.from(date))

        fun of(month: YearMonth): Quarter = Quarter(month.year, (month.monthValue - 1) / MONTHS_PER_QUARTER + 1)
    }
}

/** An inclusive date range; [end] null means open-ended. */
data class DateRange(
    val start: LocalDate,
    val end: LocalDate?,
) {
    init {
        require(end == null || !end.isBefore(start)) { "Range end $end is before start $start" }
    }

    fun contains(date: LocalDate): Boolean = !date.isBefore(start) && (end == null || !date.isAfter(end))

    /** Number of days of this range that fall inside [from]..[to] (both inclusive). */
    fun overlapDays(
        from: LocalDate,
        to: LocalDate,
    ): Long {
        val s = if (start.isAfter(from)) start else from
        val e = if (end == null || end.isAfter(to)) to else end
        return if (e.isBefore(s)) {
            0
        } else {
            java.time.temporal.ChronoUnit.DAYS
                .between(s, e) + 1
        }
    }
}
