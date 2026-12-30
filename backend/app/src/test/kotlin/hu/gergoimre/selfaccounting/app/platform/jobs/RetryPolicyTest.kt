package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Duration
import java.time.Instant

class RetryPolicyTest {
    private val policy = RetryPolicy(maxAttempts = 5, firstDelay = Duration.ofMinutes(5), maxDelay = Duration.ofMinutes(30))
    private val failedAt = Instant.parse("2026-12-27T09:00:00Z")

    @ParameterizedTest(name = "after {0} failed attempts the next one is {1} later")
    @CsvSource("1, PT5M", "2, PT10M", "3, PT20M", "4, PT30M")
    fun `the delay doubles from the first delay and is capped at the maximum`(
        attemptsMade: Int,
        delay: Duration,
    ) {
        policy.afterFailure(attemptsMade, failedAt) shouldBe RetryDecision.RetryAt(failedAt.plus(delay))
    }

    @Test
    fun `the policy gives up once the maximum number of attempts has failed`() {
        policy.afterFailure(5, failedAt) shouldBe RetryDecision.GiveUp
        policy.afterFailure(6, failedAt) shouldBe RetryDecision.GiveUp
        RetryPolicy.NONE.afterFailure(1, failedAt) shouldBe RetryDecision.GiveUp
    }

    @Test
    fun `an unlimited policy never overflows however long it has been failing`() {
        val unlimited = RetryPolicy(Int.MAX_VALUE, Duration.ofSeconds(1), Duration.ofMinutes(1))

        unlimited.delay(1_000_000) shouldBe Duration.ofMinutes(1)
        unlimited.afterFailure(1_000_000, failedAt) shouldBe RetryDecision.RetryAt(failedAt.plusSeconds(60))
    }

    @Test
    fun `a policy needs at least one attempt and no negative delay`() {
        shouldThrow<IllegalArgumentException> { RetryPolicy(0, Duration.ZERO, Duration.ZERO) }
        shouldThrow<IllegalArgumentException> { RetryPolicy(1, Duration.ofSeconds(-1), Duration.ZERO) }
    }

    @Test
    fun `configuration overrides only the values it sets`() {
        val policies =
            RetryPolicies(AppProperties(retry = mapOf("nav-sync" to AppProperties.Retry(maxAttempts = 7, maxDelay = Duration.ofHours(2)))))

        policies.forName("nav-sync", policy) shouldBe RetryPolicy(7, Duration.ofMinutes(5), Duration.ofHours(2))
        policies.forName("signals", policy) shouldBe policy
    }
}
