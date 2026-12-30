package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.ScheduledJobRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.SCHEDULED_JOB
import hu.gergoimre.selfaccounting.core.Text
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import tools.jackson.core.type.TypeReference
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** A job's persisted state: one `scheduled_job` row. */
data class JobStateRow(
    val name: String,
    val state: JobState,
    val runId: JobRunId?,
    val claimedUntil: Instant?,
    val attempts: Int,
    val nextAttemptAt: Instant?,
    val lastFireAt: Instant,
    val lastSuccessAt: Instant?,
    val lastCheckedAt: Instant?,
    val requestedAt: Instant?,
    val requestCauses: List<Text>,
)

/** What a successful claim took over: the request it consumed and the attempt it is. */
data class Claim(
    val runId: JobRunId,
    val attempt: Int,
    val causes: List<Text>,
)

@Repository
class ScheduledJobRepository(
    private val dsl: DSLContext,
    private val json: Json,
) {
    /** A job seen for the first time starts with its last fire now, so a fresh install fires nothing old. */
    fun ensure(
        name: String,
        now: Instant,
    ) {
        dsl
            .insertInto(SCHEDULED_JOB)
            .set(SCHEDULED_JOB.ID, Ids.of("scheduled-job", name))
            .set(SCHEDULED_JOB.NAME, name)
            .set(SCHEDULED_JOB.STATE, JobState.IDLE.name)
            .set(SCHEDULED_JOB.LAST_FIRE_AT, now.utc())
            .set(SCHEDULED_JOB.CREATED_AT, now.utc())
            .set(SCHEDULED_JOB.UPDATED_AT, now.utc())
            // Any unique key, not just the name: the id comes from the name, so two first sightings at
            // once collide on the primary key, which a name-only target does not cover.
            .onConflictDoNothing()
            .execute()
    }

    fun all(): List<JobStateRow> = dsl.selectFrom(SCHEDULED_JOB).orderBy(SCHEDULED_JOB.NAME).fetch(::map)

    fun find(name: String): JobStateRow? = dsl.selectFrom(SCHEDULED_JOB).where(SCHEDULED_JOB.NAME.eq(name)).fetchOne(::map)

    /**
     * Claims [name] for [runId] unless a run holds it. A retry is the next attempt; any other run
     * starts the count again and clears a GAVE_UP. The pending request is consumed into the run;
     * [fireAt], when given, becomes the last fire handled. Call inside a transaction.
     */
    fun claim(
        name: String,
        runId: JobRunId,
        retry: Boolean,
        now: Instant,
        claimedUntil: Instant,
        fireAt: Instant?,
    ): Claim? {
        val row =
            dsl
                .selectFrom(SCHEDULED_JOB)
                .where(SCHEDULED_JOB.NAME.eq(name))
                .forUpdate()
                .fetchOne() ?: return null
        if (row.state == JobState.RUNNING.name) return null
        val attempt = if (retry) attemptsOf(row) + 1 else 1
        dsl
            .update(SCHEDULED_JOB)
            .set(SCHEDULED_JOB.STATE, JobState.RUNNING.name)
            .set(SCHEDULED_JOB.RUN_ID, runId.value)
            .set(SCHEDULED_JOB.CLAIMED_UNTIL, claimedUntil.utc())
            .set(SCHEDULED_JOB.ATTEMPTS, attempt - 1)
            .set(SCHEDULED_JOB.NEXT_ATTEMPT_AT, null as OffsetDateTime?)
            .set(SCHEDULED_JOB.LAST_FIRE_AT, fireAt?.utc() ?: row.lastFireAt)
            .set(SCHEDULED_JOB.REQUESTED_AT, null as OffsetDateTime?)
            .set(SCHEDULED_JOB.REQUEST_CAUSES, JSONB.valueOf("[]"))
            .set(SCHEDULED_JOB.UPDATED_AT, now.utc())
            .where(SCHEDULED_JOB.NAME.eq(name))
            .execute()
        return Claim(runId, attempt, causes(row.requestCauses))
    }

    /** A cron fire that will not run (missed beyond its catch-up window) still counts as handled. */
    fun advanceFire(
        name: String,
        fireAt: Instant,
        now: Instant,
    ) {
        dsl
            .update(SCHEDULED_JOB)
            .set(SCHEDULED_JOB.LAST_FIRE_AT, fireAt.utc())
            .set(SCHEDULED_JOB.UPDATED_AT, now.utc())
            .where(SCHEDULED_JOB.NAME.eq(name))
            .execute()
    }

    /** Ends [runId]'s claim on success: the failure count and any pending retry are cleared. */
    fun releaseSucceeded(
        name: String,
        runId: JobRunId,
        now: Instant,
    ) {
        dsl
            .update(SCHEDULED_JOB)
            .set(SCHEDULED_JOB.STATE, JobState.IDLE.name)
            .set(SCHEDULED_JOB.RUN_ID, null as java.util.UUID?)
            .set(SCHEDULED_JOB.CLAIMED_UNTIL, null as OffsetDateTime?)
            .set(SCHEDULED_JOB.ATTEMPTS, 0)
            .set(SCHEDULED_JOB.NEXT_ATTEMPT_AT, null as OffsetDateTime?)
            .set(SCHEDULED_JOB.LAST_SUCCESS_AT, now.utc())
            .set(SCHEDULED_JOB.LAST_CHECKED_AT, now.utc())
            .set(SCHEDULED_JOB.UPDATED_AT, now.utc())
            .where(SCHEDULED_JOB.NAME.eq(name).and(SCHEDULED_JOB.RUN_ID.eq(runId.value)))
            .execute()
    }

    /** Ends [runId]'s claim after a final failure: nothing to retry, so the job is idle again, without a success. */
    fun releaseFinal(
        name: String,
        runId: JobRunId,
        now: Instant,
    ) {
        dsl
            .update(SCHEDULED_JOB)
            .set(SCHEDULED_JOB.STATE, JobState.IDLE.name)
            .set(SCHEDULED_JOB.RUN_ID, null as java.util.UUID?)
            .set(SCHEDULED_JOB.CLAIMED_UNTIL, null as OffsetDateTime?)
            .set(SCHEDULED_JOB.ATTEMPTS, 0)
            .set(SCHEDULED_JOB.NEXT_ATTEMPT_AT, null as OffsetDateTime?)
            .set(SCHEDULED_JOB.LAST_CHECKED_AT, now.utc())
            .set(SCHEDULED_JOB.UPDATED_AT, now.utc())
            .where(SCHEDULED_JOB.NAME.eq(name).and(SCHEDULED_JOB.RUN_ID.eq(runId.value)))
            .execute()
    }

    /** Ends [runId]'s claim after failed attempt [attempt]: a retry is pending at [retryAt], or (null) the job gave up. */
    fun releaseFailed(
        name: String,
        runId: JobRunId,
        attempt: Int,
        retryAt: Instant?,
        now: Instant,
    ) {
        dsl
            .update(SCHEDULED_JOB)
            .set(SCHEDULED_JOB.STATE, if (retryAt != null) JobState.RETRY_PENDING.name else JobState.GAVE_UP.name)
            .set(SCHEDULED_JOB.RUN_ID, null as java.util.UUID?)
            .set(SCHEDULED_JOB.CLAIMED_UNTIL, null as OffsetDateTime?)
            .set(SCHEDULED_JOB.ATTEMPTS, attempt)
            .set(SCHEDULED_JOB.NEXT_ATTEMPT_AT, retryAt?.utc())
            .set(SCHEDULED_JOB.LAST_CHECKED_AT, now.utc())
            .set(SCHEDULED_JOB.UPDATED_AT, now.utc())
            .where(SCHEDULED_JOB.NAME.eq(name).and(SCHEDULED_JOB.RUN_ID.eq(runId.value)))
            .execute()
    }

    /** Asks for a run; requests made before the run starts coalesce into it, each [cause] kept. */
    fun request(
        name: String,
        cause: Text?,
        now: Instant,
    ) {
        val added = JSONB.valueOf(json.write(listOfNotNull(cause)))
        dsl
            .update(SCHEDULED_JOB)
            .set(SCHEDULED_JOB.REQUESTED_AT, DSL.coalesce(SCHEDULED_JOB.REQUESTED_AT, DSL.value(now.utc())))
            .set(SCHEDULED_JOB.REQUEST_CAUSES, DSL.field("{0} || {1}", JSONB::class.java, SCHEDULED_JOB.REQUEST_CAUSES, DSL.value(added)))
            .set(SCHEDULED_JOB.UPDATED_AT, now.utc())
            .where(SCHEDULED_JOB.NAME.eq(name))
            .execute()
    }

    /** `attempts` is `not null default 0`; jOOQ types a column with a default as nullable. */
    private fun attemptsOf(r: ScheduledJobRecord): Int = checkNotNull(r.attempts) { "scheduled_job.attempts is not null" }

    private fun causes(value: JSONB?): List<Text> = value?.let { json.read(it.data(), CAUSES) } ?: emptyList()

    private fun map(r: ScheduledJobRecord) =
        JobStateRow(
            name = r.name,
            state = JobState.valueOf(r.state),
            runId = r.runId?.let(::JobRunId),
            claimedUntil = r.claimedUntil?.toInstant(),
            attempts = attemptsOf(r),
            nextAttemptAt = r.nextAttemptAt?.toInstant(),
            lastFireAt = r.lastFireAt.toInstant(),
            lastSuccessAt = r.lastSuccessAt?.toInstant(),
            lastCheckedAt = r.lastCheckedAt?.toInstant(),
            requestedAt = r.requestedAt?.toInstant(),
            requestCauses = causes(r.requestCauses),
        )

    private companion object {
        val CAUSES = object : TypeReference<List<Text>>() {}
    }
}
