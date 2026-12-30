package hu.gergoimre.selfaccounting.app

import hu.gergoimre.platform.observability.time.PlatformClockAutoConfiguration
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

/**
 * The app's clock is the platform's, configured by application.yaml: dates are Budapest dates, so a
 * UTC instant late on New Year's Eve already falls in the next tax year.
 */
class ClockZoneTest {
    private val app =
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(PlatformClockAutoConfiguration::class.java))

    @Test
    fun `the clock is in the zone the test fixtures use`() {
        app.run { context ->
            context.getBean(Clock::class.java).zone shouldBe IntegrationTest.BUDAPEST
        }
    }

    @Test
    fun `23-30 UTC on 31 December 2026 is 1 January 2027 for the app`() {
        app.run { context ->
            val zone = context.getBean(Clock::class.java).zone
            val newYearsEve = Clock.fixed(Instant.parse("2026-12-31T23:30:00Z"), zone)

            LocalDate.now(newYearsEve) shouldBe LocalDate.of(2027, 1, 1)
        }
    }
}
