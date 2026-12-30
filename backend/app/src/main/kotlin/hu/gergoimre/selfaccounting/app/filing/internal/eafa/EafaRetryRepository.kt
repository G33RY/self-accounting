package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.EAFA_SUBMISSION
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryColumnsRepository
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicies
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryTable
import org.springframework.stereotype.Repository
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The retry columns of the `eafa_submission` rows, under the "eafa" retry policy. */
@Repository
class EafaRetryRepository(
    private val retries: RetryColumnsRepository,
    private val policies: RetryPolicies,
) {
    fun claimDue(
        now: Instant,
        leaseUntil: Instant,
        batch: Int,
    ): List<UUID> = retries.claimDue(ROWS, now, leaseUntil, batch)

    fun failed(
        id: UUID,
        error: String?,
        now: Instant,
    ): RetryDecision = retries.failed(ROWS, id, policies.forName(POLICY_NAME, POLICY), error, now)

    fun abandoned(
        id: UUID,
        error: String?,
        now: Instant,
    ) = retries.abandoned(ROWS, id, error, now)

    companion object {
        const val POLICY_NAME = "eafa"

        /** NAV busy or out of reach: 6 attempts over about 2.5 hours. */
        private val POLICY = RetryPolicy(maxAttempts = 6, firstDelay = Duration.ofMinutes(5), maxDelay = Duration.ofHours(1))
        private val ROWS = RetryTable(EAFA_SUBMISSION)
    }
}
