package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.common.utc
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Table
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/**
 * A table whose rows are retried work (docs/spring-platform-adoption.md §3.1, §5.4): `attempts`
 * (failed so far), `next_attempt_at` (null: nothing due), `last_error`. The row's own status carries
 * the terminal failure.
 */
class RetryTable(
    val table: Table<*>,
) {
    val id: Field<UUID> = column("id")
    val attempts: Field<Int> = column("attempts")
    val nextAttemptAt: Field<OffsetDateTime> = column("next_attempt_at")
    val lastError: Field<String> = column("last_error")
    val updatedAt: Field<OffsetDateTime> = column("updated_at")

    private inline fun <reified T> column(name: String): Field<T> =
        requireNotNull(table.field(name, T::class.javaObjectType)) { "${table.name} has no $name column for retried work" }
}

/**
 * The retry bookkeeping every work item shares. An attempt first claims its row by moving
 * `next_attempt_at` to the end of a lease, so a sweep and an immediate attempt, or two sweeps,
 * never work on one row at once; a process that dies mid-attempt leaves the row due again when the
 * lease ends.
 */
@Repository
class RetryColumnsRepository(
    private val dsl: DSLContext,
) {
    /** Claims up to [batch] due rows, oldest due first; rows another sweep holds locked are skipped. */
    fun claimDue(
        t: RetryTable,
        now: Instant,
        leaseUntil: Instant,
        batch: Int,
    ): List<UUID> =
        dsl
            .update(t.table)
            .set(t.nextAttemptAt, leaseUntil.utc())
            .set(t.updatedAt, now.utc())
            .where(
                t.id.`in`(
                    dsl
                        .select(t.id)
                        .from(t.table)
                        .where(t.nextAttemptAt.le(now.utc()))
                        .orderBy(t.nextAttemptAt, t.id)
                        .limit(batch)
                        .forUpdate()
                        .skipLocked(),
                ),
            ).returning(t.id)
            .fetch(t.id)

    /** Claims one row if it is due; false when it is not due or another attempt holds it. */
    fun claim(
        t: RetryTable,
        id: UUID,
        now: Instant,
        leaseUntil: Instant,
    ): Boolean =
        dsl
            .update(t.table)
            .set(t.nextAttemptAt, leaseUntil.utc())
            .set(t.updatedAt, now.utc())
            .where(t.id.eq(id).and(t.nextAttemptAt.le(now.utc())))
            .execute() == 1

    /** The attempt worked: nothing is due any more. */
    fun succeeded(
        t: RetryTable,
        id: UUID,
        now: Instant,
    ) {
        dsl
            .update(t.table)
            .set(t.nextAttemptAt, null as OffsetDateTime?)
            .set(t.lastError, null as String?)
            .set(t.updatedAt, now.utc())
            .where(t.id.eq(id))
            .execute()
    }

    /**
     * The attempt failed with [error]: one more attempt counted, and the next one due when [policy]
     * says. On [RetryDecision.GiveUp] nothing is due any more; the caller sets the terminal status.
     */
    @Transactional
    fun failed(
        t: RetryTable,
        id: UUID,
        policy: RetryPolicy,
        error: String?,
        now: Instant,
    ): RetryDecision {
        val attempts =
            dsl
                .update(t.table)
                .set(t.attempts, t.attempts.plus(1))
                .set(t.lastError, error?.take(ERROR_LIMIT))
                .set(t.updatedAt, now.utc())
                .where(t.id.eq(id))
                .returning(t.attempts)
                .fetchOne(t.attempts) ?: error("${t.table.name} $id is gone")
        val decision = policy.afterFailure(attempts, now)
        dsl
            .update(t.table)
            .set(t.nextAttemptAt, (decision as? RetryDecision.RetryAt)?.at?.utc())
            .where(t.id.eq(id))
            .execute()
        return decision
    }

    /** Starts the row over, as the owner asks after it gave up: no attempts counted, due [now]. */
    fun reset(
        t: RetryTable,
        id: UUID,
        now: Instant,
    ) {
        dsl
            .update(t.table)
            .set(t.attempts, 0)
            .set(t.lastError, null as String?)
            .set(t.nextAttemptAt, now.utc())
            .set(t.updatedAt, now.utc())
            .where(t.id.eq(id))
            .execute()
    }

    /** Gives up at once (an error that a retry cannot fix): counted, recorded, nothing due. */
    fun abandoned(
        t: RetryTable,
        id: UUID,
        error: String?,
        now: Instant,
    ) {
        dsl
            .update(t.table)
            .set(t.attempts, t.attempts.plus(1))
            .set(t.lastError, error?.take(ERROR_LIMIT))
            .set(t.nextAttemptAt, null as OffsetDateTime?)
            .set(t.updatedAt, now.utc())
            .where(t.id.eq(id))
            .execute()
    }

    private companion object {
        const val ERROR_LIMIT = 2000
    }
}
