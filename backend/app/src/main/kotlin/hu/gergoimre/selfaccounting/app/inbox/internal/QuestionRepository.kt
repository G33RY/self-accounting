package hu.gergoimre.selfaccounting.app.inbox.internal

import hu.gergoimre.selfaccounting.app.inbox.api.Question
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionStatus
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.QuestionRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.QUESTION
import hu.gergoimre.selfaccounting.core.Text
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.util.UUID

/** The `question` rows. */
@Repository
class QuestionRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    /** Returns the new open question, or null when one with [dedupeKey] already exists. */
    fun insert(
        kind: String,
        text: Text,
        options: List<QuestionOption>,
        dedupeKey: String?,
        subjectType: String?,
        subjectId: UUID?,
        details: List<Text>,
    ): Question? {
        val now = clock.instant().utc()
        return dsl
            .insertInto(QUESTION)
            .set(QUESTION.ID, Ids.newId(clock))
            .set(QUESTION.KIND, kind)
            .set(QUESTION.SUBJECT_TYPE, subjectType)
            .set(QUESTION.SUBJECT_ID, subjectId)
            .set(QUESTION.TEXT, text.english)
            .set(QUESTION.TEXT_KEY, text.key)
            .set(QUESTION.TEXT_PARAMS, jsonb(text.params))
            .set(QUESTION.DETAILS, jsonb(details))
            .set(QUESTION.OPTIONS, jsonb(options))
            .set(QUESTION.STATUS, QuestionStatus.OPEN.name)
            .set(QUESTION.DEDUPE_KEY, dedupeKey)
            .set(QUESTION.CREATED_AT, now)
            .set(QUESTION.UPDATED_AT, now)
            .onConflict(QUESTION.DEDUPE_KEY)
            .doNothing()
            .returning()
            .fetchOne()
            ?.let(::map)
    }

    fun get(id: QuestionId): Question? = dsl.selectFrom(QUESTION).where(QUESTION.ID.eq(id.value)).fetchOne(::map)

    fun findAll(ids: Collection<QuestionId>): List<Question> =
        dsl
            .selectFrom(QUESTION)
            .where(
                QUESTION.ID.`in`(
                    ids.map {
                        it.value
                    },
                ),
            ).fetch(::map)

    /** The newest 500 questions, newest first; only those in [status] when given. */
    fun list(status: QuestionStatus?): List<Question> =
        dsl
            .selectFrom(QUESTION)
            .where(if (status == null) DSL.noCondition() else QUESTION.STATUS.eq(status.name))
            .orderBy(QUESTION.ID.desc())
            .limit(LIST_LIMIT)
            .fetch(::map)

    /** Stores the answer if [id] is still open; null when it is not (any more). */
    fun answer(
        id: QuestionId,
        answer: String,
        via: String,
        actor: String,
    ): Question? {
        val now = clock.instant().utc()
        return dsl
            .update(QUESTION)
            .set(QUESTION.STATUS, QuestionStatus.ANSWERED.name)
            .set(QUESTION.ANSWER, answer)
            .set(QUESTION.ANSWERED_VIA, via)
            .set(QUESTION.ANSWERED_BY, actor)
            .set(QUESTION.ANSWERED_AT, now)
            .set(QUESTION.UPDATED_AT, now)
            .where(QUESTION.ID.eq(id.value).and(QUESTION.STATUS.eq(QuestionStatus.OPEN.name)))
            .returning()
            .fetchOne()
            ?.let(::map)
    }

    fun cancelOpen(
        subjectType: String,
        subjectId: UUID,
        kind: String,
    ) {
        dsl
            .update(QUESTION)
            .set(QUESTION.STATUS, QuestionStatus.CANCELLED.name)
            .set(QUESTION.UPDATED_AT, clock.instant().utc())
            .where(
                QUESTION.SUBJECT_TYPE
                    .eq(subjectType)
                    .and(QUESTION.SUBJECT_ID.eq(subjectId))
                    .and(QUESTION.KIND.eq(kind))
                    .and(QUESTION.STATUS.eq(QuestionStatus.OPEN.name)),
            ).execute()
    }

    fun countOpen(): Int = dsl.fetchCount(QUESTION, QUESTION.STATUS.eq(QuestionStatus.OPEN.name))

    /** The answer of the answered question of [kind] with [dedupeKey]; null when there is none. */
    fun answerOf(
        dedupeKey: String,
        kind: String,
    ): String? =
        dsl
            .select(QUESTION.ANSWER)
            .from(QUESTION)
            .where(
                QUESTION.DEDUPE_KEY
                    .eq(dedupeKey)
                    .and(QUESTION.KIND.eq(kind))
                    .and(QUESTION.STATUS.eq(QuestionStatus.ANSWERED.name)),
            ).fetchOne()
            ?.value1()

    private fun jsonb(value: Any?): JSONB = JSONB.valueOf(json.write(value))

    private fun map(r: QuestionRecord) =
        Question(
            id = QuestionId(checkNotNull(r.id) { "id is null" }),
            kind = checkNotNull(r.kind) { "kind is null" },
            subjectType = r.subjectType,
            subjectId = r.subjectId,
            text =
                Text(
                    r.textKey.orEmpty(),
                    json.read(checkNotNull(r.textParams) { "text_params is null" }.data()),
                    checkNotNull(r.text) { "text is null" },
                ),
            details = json.read(checkNotNull(r.details) { "details is null" }.data()),
            options = json.read(checkNotNull(r.options) { "options is null" }.data()),
            status = QuestionStatus.valueOf(checkNotNull(r.status) { "status is null" }),
            answer = r.answer,
            answeredVia = r.answeredVia,
            answeredBy = r.answeredBy,
            answeredAt = r.answeredAt?.inUtc(),
            createdAt = checkNotNull(r.createdAt) { "created_at is null" }.inUtc(),
        )

    private companion object {
        const val LIST_LIMIT = 500
    }
}
