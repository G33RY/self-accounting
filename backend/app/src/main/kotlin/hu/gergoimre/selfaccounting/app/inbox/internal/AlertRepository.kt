package hu.gergoimre.selfaccounting.app.inbox.internal

import hu.gergoimre.platform.core.paging.InvalidCursorException
import hu.gergoimre.selfaccounting.app.inbox.api.Alert
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.AlertRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.ALERT
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.core.Text
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

/** The `alert` rows. */
@Repository
class AlertRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
    private val pages: Pages,
) {
    /** Returns the new alert, or null when one with [dedupeKey] already exists. */
    fun insert(
        code: String,
        severity: Severity,
        text: Text,
        dedupeKey: String,
        subjectType: String?,
        subjectId: UUID?,
        details: List<Text>,
    ): Alert? {
        val now = clock.instant().utc()
        return dsl
            .insertInto(ALERT)
            .set(ALERT.ID, Ids.newId(clock))
            .set(ALERT.CODE, code)
            .set(ALERT.SEVERITY, severity.name)
            .set(ALERT.MESSAGE, text.english)
            .set(ALERT.MESSAGE_KEY, text.key)
            .set(ALERT.MESSAGE_PARAMS, jsonb(text.params))
            .set(ALERT.DETAILS, jsonb(details))
            .set(ALERT.SUBJECT_TYPE, subjectType)
            .set(ALERT.SUBJECT_ID, subjectId)
            .set(ALERT.DEDUPE_KEY, dedupeKey)
            .set(ALERT.CREATED_AT, now)
            .set(ALERT.UPDATED_AT, now)
            .onConflict(ALERT.DEDUPE_KEY)
            .doNothing()
            .returning()
            .fetchOne()
            ?.let(::map)
    }

    /** An open alert as [hu.gergoimre.selfaccounting.app.inbox.api.AlertService.follow] weighs it. */
    data class OpenAlert(
        val id: AlertId,
        val dedupeKey: String,
        val severity: Severity,
        val text: Text,
    )

    /** The open alerts whose dedupe key starts with [prefix], oldest first. */
    fun open(prefix: String): List<OpenAlert> =
        dsl
            .selectFrom(ALERT)
            .where(ALERT.ACKED_AT.isNull.and(ALERT.DEDUPE_KEY.startsWith(prefix)))
            .orderBy(ALERT.ID)
            .fetch { r -> map(r).let { OpenAlert(it.id, checkNotNull(r.dedupeKey) { "dedupe_key is null" }, it.severity, it.text) } }

    /** Whether an alert other than [except] has [dedupeKey]. */
    fun keyTaken(
        dedupeKey: String,
        except: AlertId,
    ): Boolean = dsl.fetchExists(ALERT, ALERT.DEDUPE_KEY.eq(dedupeKey).and(ALERT.ID.ne(except.value)))

    /** Gives [id] a new wording, severity, details and dedupe key; its id, date and subject stay. */
    fun reword(
        id: AlertId,
        severity: Severity,
        text: Text,
        details: List<Text>,
        dedupeKey: String,
    ) {
        dsl
            .update(ALERT)
            .set(ALERT.SEVERITY, severity.name)
            .set(ALERT.MESSAGE, text.english)
            .set(ALERT.MESSAGE_KEY, text.key)
            .set(ALERT.MESSAGE_PARAMS, jsonb(text.params))
            .set(ALERT.DETAILS, jsonb(details))
            .set(ALERT.DEDUPE_KEY, dedupeKey)
            .set(ALERT.UPDATED_AT, clock.instant().utc())
            .where(ALERT.ID.eq(id.value))
            .execute()
    }

    /**
     * Acknowledges [ids] as no longer true and frees their dedupe keys (the id is appended), so the
     * same situation can be raised again should it come back. An acknowledgement by the owner keeps
     * its key: that situation stays quiet.
     */
    fun retire(
        ids: Collection<AlertId>,
        actor: String,
    ): List<AlertId> {
        if (ids.isEmpty()) return emptyList()
        val now = clock.instant().utc()
        return dsl
            .update(ALERT)
            .set(ALERT.ACKED_AT, now)
            .set(ALERT.ACKED_BY, actor)
            .set(ALERT.DEDUPE_KEY, ALERT.DEDUPE_KEY.concat(DSL.inline(RETIRED_SEPARATOR), ALERT.ID.cast(String::class.java)))
            .set(ALERT.UPDATED_AT, now)
            .where(ALERT.ID.`in`(ids.map { it.value }).and(ALERT.ACKED_AT.isNull))
            .returning(ALERT.ID)
            .fetch { AlertId(checkNotNull(it.get(ALERT.ID)) { "id is null" }) }
    }

    fun findAll(ids: Collection<AlertId>): List<Alert> =
        dsl
            .selectFrom(ALERT)
            .where(ALERT.ID.`in`(ids.map { it.value }))
            .fetch(::map)

    /** The newest 500 alerts, newest first; the acknowledged ones only when [includeAcked]. */
    fun list(includeAcked: Boolean): List<Alert> =
        dsl
            .selectFrom(ALERT)
            .where(if (includeAcked) DSL.noCondition() else ALERT.ACKED_AT.isNull)
            .orderBy(ALERT.ID.desc())
            .limit(LIST_LIMIT)
            .fetch(::map)

    /** One page of the alerts, newest first and ties by id, newest first (§4.5); the acknowledged ones only when [includeAcked]. */
    fun page(
        includeAcked: Boolean,
        cursor: String?,
        size: Int,
    ): PageResponse<Alert> {
        val filters = mapOf("includeAcked" to includeAcked)
        val pageSize = pages.size(size)
        val after = pages.after(cursor, filters)?.let(::afterRow)
        val rows =
            dsl
                .selectFrom(ALERT)
                .where(listOfNotNull(ALERT.ACKED_AT.isNull.takeUnless { includeAcked }, after))
                .orderBy(ALERT.CREATED_AT.desc(), ALERT.ID.desc())
                .limit(pages.fetchSize(pageSize))
                .fetch(::map)
        return pages.page(rows, pageSize, filters) { mapOf(CREATED_AT to it.createdAt.toString(), ID to it.id.toString()) }
    }

    /** Rows after the cursor's; a signed cursor of another list decodes too, so its keys are checked. */
    private fun afterRow(position: Map<String, String>): Condition {
        val createdAt = position[CREATED_AT]?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
        val id = position[ID]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (createdAt == null || id == null) throw InvalidCursorException("The cursor is not one of the alert list")
        return DSL.row(ALERT.CREATED_AT, ALERT.ID).lt(createdAt, id)
    }

    /** Acknowledges [id] unless it already is (the first acknowledgement is kept); null when there is no such alert. */
    fun ack(
        id: AlertId,
        actor: String,
    ): Alert? {
        val now = clock.instant().utc()
        return dsl
            .update(ALERT)
            .set(ALERT.ACKED_AT, DSL.coalesce(ALERT.ACKED_AT, DSL.`val`(now)))
            .set(ALERT.ACKED_BY, DSL.coalesce(ALERT.ACKED_BY, DSL.`val`(actor)))
            .set(ALERT.UPDATED_AT, now)
            .where(ALERT.ID.eq(id.value))
            .returning()
            .fetchOne()
            ?.let(::map)
    }

    /** Acknowledges the open alerts about [subjectType] [subjectId] or with [dedupeKey]; returns their ids. */
    fun ackOpen(
        actor: String,
        subjectType: String?,
        subjectId: UUID?,
        dedupeKey: String?,
    ): List<AlertId> {
        val now = clock.instant().utc()
        // A null argument matches nothing, as `column = null` did in SQL (jOOQ would render `eq(null)` as `is null`).
        val aboutSubject =
            if (subjectType != null && subjectId != null) {
                ALERT.SUBJECT_TYPE.eq(subjectType).and(ALERT.SUBJECT_ID.eq(subjectId))
            } else {
                DSL.falseCondition()
            }
        val withKey = if (dedupeKey != null) ALERT.DEDUPE_KEY.eq(dedupeKey) else DSL.falseCondition()
        return dsl
            .update(ALERT)
            .set(ALERT.ACKED_AT, now)
            .set(ALERT.ACKED_BY, actor)
            .set(ALERT.UPDATED_AT, now)
            .where(ALERT.ACKED_AT.isNull.and(aboutSubject.or(withKey)))
            .returning(ALERT.ID)
            .fetch { AlertId(checkNotNull(it.get(ALERT.ID)) { "id is null" }) }
    }

    /** The dedupe keys of every alert with [code], acknowledged or not. */
    fun dedupeKeys(code: String): List<String> =
        dsl
            .select(ALERT.DEDUPE_KEY)
            .from(ALERT)
            .where(ALERT.CODE.eq(code))
            .fetch { checkNotNull(it.value1()) { "dedupe_key is null" } }

    private fun jsonb(value: Any?): JSONB = JSONB.valueOf(json.write(value))

    private fun map(r: AlertRecord) =
        Alert(
            id = AlertId(checkNotNull(r.id) { "id is null" }),
            code = checkNotNull(r.code) { "code is null" },
            severity = Severity.valueOf(checkNotNull(r.severity) { "severity is null" }),
            text =
                Text(
                    r.messageKey.orEmpty(),
                    json.read(checkNotNull(r.messageParams) { "message_params is null" }.data()),
                    checkNotNull(r.message) { "message is null" },
                ),
            details = json.read(checkNotNull(r.details) { "details is null" }.data()),
            subjectType = r.subjectType,
            subjectId = r.subjectId,
            createdAt = checkNotNull(r.createdAt) { "created_at is null" }.inUtc(),
            ackedAt = r.ackedAt?.inUtc(),
            ackedBy = r.ackedBy,
        )

    private companion object {
        const val LIST_LIMIT = 500

        /** Between a retired alert's dedupe key and its id. */
        const val RETIRED_SEPARATOR = "#retired:"

        /** The cursor's sort key parts. */
        const val CREATED_AT = "createdAt"
        const val ID = "id"
    }
}
