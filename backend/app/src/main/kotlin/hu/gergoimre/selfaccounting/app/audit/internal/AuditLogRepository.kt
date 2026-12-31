package hu.gergoimre.selfaccounting.app.audit.internal

import hu.gergoimre.platform.core.paging.InvalidCursorException
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.AuditLogRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.AUDIT_LOG
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

/** An `audit_log` row as stored: codes, ids and the details' JSON. */
data class AuditRow(
    val id: AuditEntryId,
    val at: OffsetDateTime,
    val actor: String,
    val action: String,
    val subjectType: String?,
    val subjectId: UUID?,
    val details: String,
)

/** The append-only `audit_log` rows. */
@Repository
class AuditLogRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
    private val pages: Pages,
) {
    fun insert(
        actor: String,
        action: String,
        subjectType: String?,
        subjectId: UUID?,
        detailsJson: String,
    ) {
        val now = clock.instant().utc()
        dsl
            .insertInto(AUDIT_LOG)
            .set(AUDIT_LOG.ID, Ids.newId(clock))
            .set(AUDIT_LOG.ACTOR, actor)
            .set(AUDIT_LOG.ACTION, action)
            .set(AUDIT_LOG.SUBJECT_TYPE, subjectType)
            .set(AUDIT_LOG.SUBJECT_ID, subjectId)
            .set(AUDIT_LOG.DETAILS, JSONB.valueOf(detailsJson))
            .set(AUDIT_LOG.CREATED_AT, now)
            .set(AUDIT_LOG.UPDATED_AT, now)
            .execute()
    }

    /** One page of the entries, newest first: ids are UUIDv7, so their order is the time order (§4.5). */
    fun page(
        cursor: String?,
        size: Int,
    ): PageResponse<AuditRow> {
        val filters = emptyMap<String, Any?>()
        val pageSize = pages.size(size)
        val after = pages.after(cursor, filters)?.let(::afterRow)
        val rows =
            dsl
                .selectFrom(AUDIT_LOG)
                .where(listOfNotNull(after))
                .orderBy(AUDIT_LOG.ID.desc())
                .limit(pages.fetchSize(pageSize))
                .fetch(::map)
        return pages.page(rows, pageSize, filters) { mapOf(ID to it.id.toString()) }
    }

    /** The newest [limit] entries about one subject, newest first. */
    fun ofSubject(
        subjectType: String,
        subjectId: UUID,
        limit: Int,
    ): List<AuditRow> =
        dsl
            .selectFrom(AUDIT_LOG)
            .where(AUDIT_LOG.SUBJECT_TYPE.eq(subjectType).and(AUDIT_LOG.SUBJECT_ID.eq(subjectId)))
            .orderBy(AUDIT_LOG.ID.desc())
            .limit(limit)
            .fetch(::map)

    /** Rows after the cursor's; a signed cursor of another list decodes too, so its key is checked. */
    private fun afterRow(position: Map<String, String>) =
        position[ID]?.let { runCatching { UUID.fromString(it) }.getOrNull() }?.let(AUDIT_LOG.ID::lt)
            ?: throw InvalidCursorException("The cursor is not one of the audit log")

    private fun map(r: AuditLogRecord) =
        AuditRow(
            id = AuditEntryId(checkNotNull(r.id) { "id is null" }),
            // The JDBC driver read `timestamptz` as UTC; the entry keeps that offset whatever the session's time zone.
            at = checkNotNull(r.createdAt) { "created_at is null" }.toInstant().utc(),
            actor = checkNotNull(r.actor) { "actor is null" },
            action = checkNotNull(r.action) { "action is null" },
            subjectType = r.subjectType,
            subjectId = r.subjectId,
            details = checkNotNull(r.details) { "details is null" }.data(),
        )

    private companion object {
        /** The cursor's sort key. */
        const val ID = "id"
    }
}
