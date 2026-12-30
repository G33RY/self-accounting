package hu.gergoimre.selfaccounting.core.time

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class WorkingDaysTest {
    private val days = RuleBook.DEFAULT.workingDays

    @Test
    fun `a deadline on a working day stays`() {
        days.deadline(d("2027-01-12")) shouldBe d("2027-01-12")
    }

    @Test
    fun `a deadline on a Sunday moves to Monday`() {
        days.deadline(d("2026-12-20")) shouldBe d("2026-12-21")
    }

    @Test
    fun `a swapped working Saturday counts as a working day`() {
        days.isWorkingDay(d("2026-12-12")) shouldBe true
        days.isWorkingDay(d("2026-12-24")) shouldBe false
    }

    @Test
    fun `Easter Monday 2027 is a holiday, so a deadline on it moves to Tuesday`() {
        WorkingDays.easterSunday(2027) shouldBe d("2027-03-28")
        days.deadline(d("2027-03-29")) shouldBe d("2027-03-30")
    }

    @Test
    fun `2027 deadlines are provisional until the swap decree appears`() {
        days.isProvisional(d("2027-05-20")) shouldBe true
        days.isProvisional(d("2026-11-20")) shouldBe false
    }

    @Test
    fun `the statutory fallback treats Dec 24 as a holiday only from 2027`() {
        WorkingDays
            .statutoryOnly(2025)
            .fixedHolidays.value
            .contains(java.time.MonthDay.of(12, 24)) shouldBe false
        WorkingDays
            .statutoryOnly(2028)
            .fixedHolidays.value
            .contains(java.time.MonthDay.of(12, 24)) shouldBe true
    }

    @Test
    fun `a year without a rule book still gets statutory holidays, flagged provisional`() {
        days.deadline(d("2028-01-01")) shouldBe d("2028-01-03")
        days.isProvisional(d("2028-01-20")) shouldBe true
    }
}
