package hu.gergoimre.selfaccounting.nav.common

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

class DateWindowsTest {
    @Test
    fun `a range within 35 days is queried as one window`() {
        DateWindows.split(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)) shouldContainExactly
            listOf(LocalDate.of(2026, 12, 1) to LocalDate.of(2026, 12, 31))
    }

    @Test
    fun `a whole year is covered by consecutive windows of at most 35 days without gaps`() {
        val windows = DateWindows.split(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))

        windows.first().first shouldBe LocalDate.of(2026, 1, 1)
        windows.last().second shouldBe LocalDate.of(2026, 12, 31)
        windows.all { (from, to) -> ChronoUnit.DAYS.between(from, to) + 1 <= 35 } shouldBe true
        windows.zipWithNext().all { (a, b) -> a.second.plusDays(1) == b.first } shouldBe true
    }

    @Test
    fun `a timestamp range longer than 35 days is split at 35-day boundaries`() {
        val from = Instant.parse("2026-01-01T00:00:00Z")

        DateWindows.split(from, from.plus(40, ChronoUnit.DAYS)) shouldContainExactly
            listOf(
                from to from.plus(35, ChronoUnit.DAYS),
                from.plus(35, ChronoUnit.DAYS) to from.plus(40, ChronoUnit.DAYS),
            )
    }
}
