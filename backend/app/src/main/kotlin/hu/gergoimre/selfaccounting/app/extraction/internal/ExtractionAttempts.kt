package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicies
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * Which documents are due for extraction and what a failed attempt means, on the document rows'
 * retry columns (docs/spring-platform-adoption.md §5.4). Policy `extraction`:
 * [AppProperties.Anthropic.maxAttempts] attempts, 2 minutes apart and doubling, at most an hour.
 */
@Component
class ExtractionAttempts(
    private val retries: DocumentRetryRepository,
    private val policies: RetryPolicies,
    private val props: AppProperties,
    private val clock: Clock,
) {
    /** The documents due now, each claimed for the length of one sweep so no other sweep takes it. */
    fun claimDue(): List<DocumentId> {
        val now = clock.instant()
        return retries.claimDue(now, now.plus(ExtractionService.SWEEP_TIMEOUT), BATCH)
    }

    /** Read, or handed to the owner: nothing is due any more. */
    fun succeeded(id: DocumentId) = retries.succeeded(id, clock.instant())

    fun failed(
        id: DocumentId,
        error: String?,
    ): RetryDecision = retries.failed(id, policy(), error, clock.instant())

    private fun policy(): RetryPolicy =
        policies.forName(
            ExtractionService.JOB,
            RetryPolicy(maxAttempts = props.anthropic.maxAttempts, firstDelay = FIRST_DELAY, maxDelay = MAX_DELAY),
        )

    private companion object {
        const val BATCH = 20
        val FIRST_DELAY: Duration = Duration.ofMinutes(2)
        val MAX_DELAY: Duration = Duration.ofHours(1)
    }
}
