package hu.gergoimre.selfaccounting.core.time

import hu.gergoimre.selfaccounting.core.rules.Sourced
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay

/**
 * Hungarian working-day calendar for one year: statutory holidays (Mt. 102. §) plus the yearly
 * decree that swaps rest days and working Saturdays (áthelyezett munkanapok).
 */
data class WorkCalendarYear(
    val year: Int,
    /** Fixed-date holidays that are law in this year (Dec 24 is statutory from 2027). */
    val fixedHolidays: Sourced<Set<MonthDay>>,
    /** Weekdays made rest days by the yearly swap decree. */
    val extraRestDays: Sourced<Set<LocalDate>>,
    /** Saturdays made working days by the yearly swap decree. */
    val workingSaturdays: Sourced<Set<LocalDate>>,
)

/**
 * Decides whether a day is a working day and moves deadlines that fall on a non-working day to the
 * next working day ("Ha a határidő utolsó napja munkaszüneti nap, a határidő a következő munkanapon
 * jár le"). A working Saturday from the swap decree counts as a working day.
 */
class WorkingDays(
    private val years: Map<Int, WorkCalendarYear>,
) {
    /**
     * The calendar for [year]. A year without a rule book (e.g. a January 2028 deadline while only
     * 2027 is known) falls back to the statutory holidays with no swaps, marked provisional, so
     * deadlines are still computed and flagged rather than missing.
     */
    fun calendarFor(year: Int): WorkCalendarYear = years[year] ?: statutoryOnly(year)

    fun isWorkingDay(date: LocalDate): Boolean {
        val cal = calendarFor(date.year)
        return date in cal.workingSaturdays.value || !isRestDay(date, cal)
    }

    private fun isRestDay(
        date: LocalDate,
        cal: WorkCalendarYear,
    ): Boolean =
        when {
            date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY -> true
            MonthDay.from(date) in cal.fixedHolidays.value -> true
            date in movableHolidays(date.year) -> true
            else -> date in cal.extraRestDays.value
        }

    /** The deadline itself if it is a working day, otherwise the next working day. */
    fun deadline(nominal: LocalDate): LocalDate {
        var d = nominal
        while (!isWorkingDay(d)) d = d.plusDays(1)
        return d
    }

    /** Whether the deadline for [nominal] relies on a provisional calendar (e.g. swap decree not yet published). */
    fun isProvisional(nominal: LocalDate): Boolean {
        val shifted = deadline(nominal)
        return listOf(nominal.year, shifted.year).distinct().any { y ->
            val c = calendarFor(y)
            c.fixedHolidays.isProvisional || c.extraRestDays.isProvisional || c.workingSaturdays.isProvisional
        }
    }

    companion object {
        private val statutoryFixedHolidays =
            setOf(
                MonthDay.of(1, 1),
                MonthDay.of(3, 15),
                MonthDay.of(5, 1),
                MonthDay.of(8, 20),
                MonthDay.of(10, 23),
                MonthDay.of(11, 1),
                MonthDay.of(12, 25),
                MonthDay.of(12, 26),
            )

        /** Mt. 102. §: Dec 24 became a statutory holiday from 2027 (Országgyűlés, 2026-11-03). */
        private const val CHRISTMAS_EVE_HOLIDAY_FROM = 2027
        private val CHRISTMAS_EVE = MonthDay.of(12, 24)

        private const val GOOD_FRIDAY_BEFORE_EASTER_DAYS = 2L
        private const val WHIT_MONDAY_AFTER_EASTER_DAYS = 50L

        fun statutoryOnly(year: Int): WorkCalendarYear {
            val note = "no rule book for $year: statutory holidays only, swap decree unknown"
            val fixed = if (year >= CHRISTMAS_EVE_HOLIDAY_FROM) statutoryFixedHolidays + CHRISTMAS_EVE else statutoryFixedHolidays
            return WorkCalendarYear(
                year = year,
                fixedHolidays = Sourced.provisional(fixed, note),
                extraRestDays = Sourced.provisional(emptySet(), note),
                workingSaturdays = Sourced.provisional(emptySet(), note),
            )
        }

        /** Good Friday, Easter Monday and Whit Monday (Easter and Whit Sunday are Sundays anyway). */
        fun movableHolidays(year: Int): Set<LocalDate> {
            val easter = easterSunday(year)
            return setOf(
                easter.minusDays(GOOD_FRIDAY_BEFORE_EASTER_DAYS),
                easter.plusDays(1),
                easter.plusDays(WHIT_MONDAY_AFTER_EASTER_DAYS),
            )
        }

        /** Gregorian Easter Sunday. */
        fun easterSunday(year: Int): LocalDate = AnonymousGregorianEaster.sunday(year)
    }
}

/**
 * The anonymous Gregorian Easter algorithm (Meeus/Jones/Butcher, J. Meeus: Astronomical Algorithms,
 * ch. 8). The constants are the algorithm's published ones; the names say which step uses each.
 */
private object AnonymousGregorianEaster {
    private const val METONIC_CYCLE_YEARS = 19
    private const val YEARS_PER_CENTURY = 100
    private const val LEAP_YEAR_CYCLE = 4
    private const val LUNAR_CORRECTION_OFFSET = 8
    private const val LUNAR_CORRECTION_PERIOD = 25
    private const val SOLAR_CORRECTION_DIVISOR = 3
    private const val EPACT_OFFSET = 15
    private const val EPACT_MODULUS = 30
    private const val WEEKDAY_OFFSET = 32
    private const val DAYS_PER_WEEK = 7
    private const val LATE_FULL_MOON_GOLDEN_FACTOR = 11
    private const val LATE_FULL_MOON_WEEKDAY_FACTOR = 22
    private const val LATE_FULL_MOON_DIVISOR = 451
    private const val MARCH_22_OFFSET = 114
    private const val MONTH_DIVISOR = 31

    fun sunday(year: Int): LocalDate {
        val a = year % METONIC_CYCLE_YEARS
        val b = year / YEARS_PER_CENTURY
        val c = year % YEARS_PER_CENTURY
        val d = b / LEAP_YEAR_CYCLE
        val e = b % LEAP_YEAR_CYCLE
        val f = (b + LUNAR_CORRECTION_OFFSET) / LUNAR_CORRECTION_PERIOD
        val g = (b - f + 1) / SOLAR_CORRECTION_DIVISOR
        val h = (METONIC_CYCLE_YEARS * a + b - d - g + EPACT_OFFSET) % EPACT_MODULUS
        val i = c / LEAP_YEAR_CYCLE
        val k = c % LEAP_YEAR_CYCLE
        val l = (WEEKDAY_OFFSET + 2 * e + 2 * i - h - k) % DAYS_PER_WEEK
        val m = (a + LATE_FULL_MOON_GOLDEN_FACTOR * h + LATE_FULL_MOON_WEEKDAY_FACTOR * l) / LATE_FULL_MOON_DIVISOR
        val month = (h + l - DAYS_PER_WEEK * m + MARCH_22_OFFSET) / MONTH_DIVISOR
        val day = (h + l - DAYS_PER_WEEK * m + MARCH_22_OFFSET) % MONTH_DIVISOR + 1
        return LocalDate.of(year, month, day)
    }
}

/** Thrown when a computation needs a tax year that has no rule book yet. */
class MissingRulesException(
    message: String,
) : RuntimeException(message)
