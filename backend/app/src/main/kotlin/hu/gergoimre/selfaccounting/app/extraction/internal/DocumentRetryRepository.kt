package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.DOCUMENT
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryColumnsRepository
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryTable
import org.springframework.stereotype.Repository
import java.time.Instant

/** The extraction retry columns of the `document` rows. */
@Repository
class DocumentRetryRepository(
    private val retries: RetryColumnsRepository,
) {
    fun claimDue(
        now: Instant,
        leaseUntil: Instant,
        batch: Int,
    ): List<DocumentId> = retries.claimDue(DOCUMENTS, now, leaseUntil, batch).map(::DocumentId)

    fun succeeded(
        id: DocumentId,
        now: Instant,
    ) = retries.succeeded(DOCUMENTS, id.value, now)

    fun failed(
        id: DocumentId,
        policy: RetryPolicy,
        error: String?,
        now: Instant,
    ): RetryDecision = retries.failed(DOCUMENTS, id.value, policy, error, now)

    private companion object {
        val DOCUMENTS = RetryTable(DOCUMENT)
    }
}
