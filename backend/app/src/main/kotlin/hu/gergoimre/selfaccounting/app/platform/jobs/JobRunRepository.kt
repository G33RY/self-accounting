package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.platform.core.paging.InvalidCursorException
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.JobRunRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.JOB_RUN
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.core.Text
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import tools.jackson.core.JacksonException
import java.time.Instant
import java.util.UUID

/** One journal row: a run of a job, or a cron fire it missed. */
data class JobRun(
    val id: JobRunId,
    val job: String,
    val trigger: JobTrigger,
    /** The cron fire the run is for (scheduled, caught up or missed). */
    val scheduledFor: Instant?,
    val attempt: Int,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val outcome: RunOutcome,
    /**
     * What a finished run did, in the request's language; null while it runs, for a run that did
     * nothing, and for a failed run unless the job said what it did ([JobRunFailed]).
     */
    val summary: Text?,
    val error: String?,
    /** When the failed job tries again; null when it gave up or did not fail. */
    val nextAttemptAt: Instant?,
)

@Repository
class JobRunRepository(
    private val dsl: DSLContext,
    private val pages: Pages,
    private val json: Json,
) {
    fun start(
        id: JobRunId,
        job: String,
        trigger: JobTrigger,
        attempt: Int,
        scheduledFor: Instant?,
        now: Instant,
    ) {
        dsl
            .insertInto(JOB_RUN)
            .set(JOB_RUN.ID, id.value)
            .set(JOB_RUN.JOB, job)
            .set(JOB_RUN.TRIGGER, trigger.name)
            .set(JOB_RUN.ATTEMPT, attempt)
            .set(JOB_RUN.SCHEDULED_FOR, scheduledFor?.utc())
            .set(JOB_RUN.STARTED_AT, now.utc())
            .set(JOB_RUN.OUTCOME, RunOutcome.RUNNING.name)
            .set(JOB_RUN.CREATED_AT, now.utc())
            .set(JOB_RUN.UPDATED_AT, now.utc())
            .execute()
    }

    /** A cron fire that did not run on time: a finished row of its own. */
    fun missed(
        id: JobRunId,
        job: String,
        scheduledFor: Instant,
        now: Instant,
    ) {
        dsl
            .insertInto(JOB_RUN)
            .set(JOB_RUN.ID, id.value)
            .set(JOB_RUN.JOB, job)
            .set(JOB_RUN.TRIGGER, JobTrigger.SCHEDULED.name)
            .set(JOB_RUN.ATTEMPT, 1)
            .set(JOB_RUN.SCHEDULED_FOR, scheduledFor.utc())
            .set(JOB_RUN.STARTED_AT, now.utc())
            .set(JOB_RUN.FINISHED_AT, now.utc())
            .set(JOB_RUN.OUTCOME, RunOutcome.MISSED.name)
            .set(JOB_RUN.CREATED_AT, now.utc())
            .set(JOB_RUN.UPDATED_AT, now.utc())
            .execute()
    }

    fun finish(
        id: JobRunId,
        outcome: RunOutcome,
        summary: Text?,
        error: String?,
        nextAttemptAt: Instant?,
        now: Instant,
    ) {
        dsl
            .update(JOB_RUN)
            .set(JOB_RUN.OUTCOME, outcome.name)
            .set(JOB_RUN.FINISHED_AT, now.utc())
            .set(JOB_RUN.SUMMARY, summary?.let(json::write))
            .set(JOB_RUN.ERROR, error?.take(TEXT_LIMIT))
            .set(JOB_RUN.NEXT_ATTEMPT_AT, nextAttemptAt?.utc())
            .set(JOB_RUN.UPDATED_AT, now.utc())
            .where(JOB_RUN.ID.eq(id.value))
            .execute()
    }

    /** An idle sweep leaves no row (otherwise there would be one a minute). */
    fun delete(id: JobRunId) {
        dsl.deleteFrom(JOB_RUN).where(JOB_RUN.ID.eq(id.value)).execute()
    }

    fun get(id: JobRunId): JobRun? = dsl.selectFrom(JOB_RUN).where(JOB_RUN.ID.eq(id.value)).fetchOne(::map)

    /** One page of the journal, newest first: ids are UUIDv7, so their order is the time order (§4.5). */
    fun page(
        cursor: String?,
        size: Int,
    ): PageResponse<JobRun> {
        val filters = emptyMap<String, Any?>()
        val pageSize = pages.size(size)
        val after = pages.after(cursor, filters)?.let(::afterRow)
        val rows =
            dsl
                .selectFrom(JOB_RUN)
                .where(listOfNotNull(after))
                .orderBy(JOB_RUN.ID.desc())
                .limit(pages.fetchSize(pageSize))
                .fetch(::map)
        return pages.page(rows, pageSize, filters) { mapOf(ID to it.id.toString()) }
    }

    /** Rows after the cursor's; a signed cursor of another list decodes too, so its key is checked. */
    private fun afterRow(position: Map<String, String>) =
        position[ID]?.let { runCatching { UUID.fromString(it) }.getOrNull() }?.let(JOB_RUN.ID::lt)
            ?: throw InvalidCursorException("The cursor is not one of the job journal")

    /** The latest MISSED row of [job] with no later run: a missed run nobody has caught up yet. */
    fun openMissed(job: String): JobRun? = latest(job)?.takeIf { it.outcome == RunOutcome.MISSED }

    /** The latest finished run of [job]. */
    fun lastFinished(job: String): JobRun? = latest(job, finishedOnly = true)

    /** The latest row of [job], running or finished (or only finished). */
    fun latest(
        job: String,
        finishedOnly: Boolean = false,
    ): JobRun? =
        dsl
            .selectFrom(JOB_RUN)
            .where(JOB_RUN.JOB.eq(job))
            .and(if (finishedOnly) JOB_RUN.FINISHED_AT.isNotNull else DSL.noCondition())
            .orderBy(LATEST_FIRST)
            .limit(1)
            .fetchOne(::map)

    private fun map(r: JobRunRecord) =
        JobRun(
            id = JobRunId(r.id),
            job = r.job,
            trigger = JobTrigger.valueOf(r.trigger),
            scheduledFor = r.scheduledFor?.toInstant(),
            attempt = r.attempt,
            startedAt = r.startedAt.toInstant(),
            finishedAt = r.finishedAt?.toInstant(),
            outcome = RunOutcome.valueOf(r.outcome),
            summary = r.summary?.let(::summary),
            error = r.error,
            nextAttemptAt = r.nextAttemptAt?.toInstant(),
        )

    /**
     * The stored result: a text as key, parameters and English. Versions before that stored the result
     * object's `toString()`, which shows ids and class names, so such a row reads as a plain sentence.
     */
    private fun summary(stored: String): Text =
        try {
            json.read(stored, Text::class.java).takeIf { it.key.isNotEmpty() }
        } catch (_: JacksonException) {
            // Free text from before the results were catalog texts: it is replaced below, never shown.
            null
        } ?: Catalog.text("job.result.unrecorded")

    private companion object {
        const val TEXT_LIMIT = 2000

        /** The cursor's sort key. */
        const val ID = "id"

        /**
         * Latest row first. A catch-up run starts in the same moment its missed fire is journalled and
         * is journalled first, so a row's id alone would put the miss after the run that covers it: a
         * run started at the same time comes before a MISSED row.
         */
        val LATEST_FIRST =
            listOf(
                JOB_RUN.STARTED_AT.desc(),
                DSL.`when`(JOB_RUN.OUTCOME.eq(RunOutcome.MISSED.name), 1).otherwise(0).asc(),
                JOB_RUN.ID.desc(),
            )
    }
}
