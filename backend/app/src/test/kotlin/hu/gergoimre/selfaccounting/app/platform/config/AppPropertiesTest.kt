package hu.gergoimre.selfaccounting.app.platform.config

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.LocalDate

class AppPropertiesTest {
    @EnableConfigurationProperties(AppProperties::class)
    class Config

    private fun start(managedFrom: String) =
        ApplicationContextRunner().withUserConfiguration(Config::class.java).withPropertyValues("app.managed-from=$managedFrom")

    @Test
    fun `MANAGED_FROM is the first day of a month, or blank`() {
        AppProperties(managedFrom = "2027-04-01").managedFromDate shouldBe LocalDate.parse("2027-04-01")
        AppProperties(managedFrom = " ").managedFromDate.shouldBeNull()
        shouldThrow<IllegalArgumentException> { AppProperties(managedFrom = "2027-04-15") }.message shouldContain
            "first day of a month (e.g. 2027-04-01)"
        shouldThrow<IllegalArgumentException> { AppProperties(managedFrom = "április") }.message shouldContain "ISO date"
    }

    @Test
    fun `the app does not start with a MANAGED_FROM that is not a month start`() {
        start("2027-04-15").run { context ->
            val failure = context.startupFailure.shouldNotBeNull()
            generateSequence(failure) { it.cause }.last().message.shouldNotBeNull() shouldContain
                "MANAGED_FROM must be the first day of a month"
        }
        start("2027-04-01").run { context ->
            context.startupFailure.shouldBeNull()
            context.getBean(AppProperties::class.java).managedFromDate shouldBe LocalDate.parse("2027-04-01")
        }
    }
}
