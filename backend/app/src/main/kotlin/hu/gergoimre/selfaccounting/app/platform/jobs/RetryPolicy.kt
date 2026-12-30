package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * The one retry rule for jobs, work items and the Telegram backoff (docs/spring-platform-adoption.md
 * §5.4): exponential, capped, no jitter (one node, one owner).
 */
data class RetryPolicy(
    val maxAttempts: Int,
    val firstDelay: Duration,
    val maxDelay: Duration,
) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1, got $maxAttempts" }
        require(!firstDelay.isNegative && !maxDelay.isNegative) { "delays must not be negative" }
    }

    /** After [attemptsMade] failed attempts: retry at firstDelay × 2^(attemptsMade − 1), capped at maxDelay, or give up. */
    fun afterFailure(
        attemptsMade: Int,
        failedAt: Instant,
    ): RetryDecision = if (attemptsMade >= maxAttempts) RetryDecision.GiveUp else RetryDecision.RetryAt(failedAt.plus(delay(attemptsMade)))

    /** The wait after [attemptsMade] failures, whether or not the policy would still retry. */
    fun delay(attemptsMade: Int): Duration {
        // Long past the cap anyway; the bound keeps the multiplication from overflowing.
        val doublings = (attemptsMade - 1).coerceIn(0, MAX_DOUBLINGS)
        return minOf(firstDelay.multipliedBy(1L shl doublings), maxDelay)
    }

    companion object {
        /** One attempt: a failure is final at once. */
        val NONE = RetryPolicy(1, Duration.ZERO, Duration.ZERO)

        /** Three attempts, 5 minutes apart and doubling: a daily job still ends well before its next day (§5.3). */
        val DAILY_JOB = RetryPolicy(maxAttempts = 3, firstDelay = Duration.ofMinutes(5), maxDelay = Duration.ofHours(1))
        private const val MAX_DOUBLINGS = 40
    }
}

sealed interface RetryDecision {
    data class RetryAt(
        val at: Instant,
    ) : RetryDecision

    data object GiveUp : RetryDecision
}

/**
 * The policies in force: `app.retry.<name>` from configuration where it is set, otherwise the
 * default the caller gives (the values of docs/spring-platform-adoption.md §5.3).
 */
@Component
class RetryPolicies(
    private val props: AppProperties,
) {
    fun forName(
        name: String,
        default: RetryPolicy,
    ): RetryPolicy {
        val configured = props.retry[name] ?: return default
        return RetryPolicy(
            configured.maxAttempts ?: default.maxAttempts,
            configured.firstDelay ?: default.firstDelay,
            configured.maxDelay ?: default.maxDelay,
        )
    }

    fun forJob(job: ScheduledJob): RetryPolicy = forName(job.name, job.retry)
}
