package hu.gergoimre.selfaccounting.app.document.internal

import hu.gergoimre.platform.core.paging.InvalidCursorException
import hu.gergoimre.selfaccounting.app.document.api.Document
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.EmailOrigin
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.DOCUMENT
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

/** A new `document` row; [dueForExtraction]: extraction is due at once. */
data class NewDocument(
    val id: UUID,
    val sha256: String,
    val source: DocumentSource,
    val fileName: String?,
    val mimeType: String,
    val sizeBytes: Long,
    val storageKey: String,
    val origin: EmailOrigin?,
    val status: DocumentStatus,
    val dueForExtraction: Boolean,
)

/** Where a document's original is stored, for the storage integrity check. */
data class StoredOriginal(
    val id: DocumentId,
    val fileName: String?,
    val key: String,
)

/** The `document` rows; [Document.invoiceId] is left null (the invoice module owns that link). */
@Repository
class DocumentRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
    private val pages: Pages,
) {
    /** Inserts [document] unless one with the same content hash exists; returns the id or null. */
    fun insert(document: NewDocument): DocumentId? {
        val now = clock.instant().utc()
        val record =
            dsl.newRecord(DOCUMENT).apply {
                id = document.id
                sha256 = document.sha256
                source = document.source.name
                fileName = document.fileName
                mimeType = document.mimeType
                sizeBytes = document.sizeBytes
                storageKey = document.storageKey
                emailFrom = document.origin?.from
                emailSubject = document.origin?.subject
                emailMessageId = document.origin?.messageId
                status = document.status.name
                nextAttemptAt = if (document.dueForExtraction) now else null
                receivedAt = now
                createdAt = now
                updatedAt = now
            }
        return dsl
            .insertInto(DOCUMENT)
            .set(record)
            .onConflict(DOCUMENT.SHA256)
            .doNothing()
            .returning(DOCUMENT.ID)
            .fetchOne(DOCUMENT.ID)
            ?.let(::DocumentId)
    }

    fun find(id: DocumentId): Document? = selectDocument(DOCUMENT.ID.eq(id.value)).fetchOne(::map)

    fun findAll(ids: Collection<DocumentId>): List<Document> = selectDocument(DOCUMENT.ID.`in`(ids.map { it.value })).fetch(::map)

    fun findBySha(sha: String): Document? = selectDocument(DOCUMENT.SHA256.eq(sha)).fetchOne(::map)

    /** One page of the documents in [status] (all when null), newest received first and ties by id, newest first (§4.5). */
    fun page(
        status: DocumentStatus?,
        cursor: String?,
        size: Int,
    ): PageResponse<Document> {
        val filters = mapOf("status" to status)
        val pageSize = pages.size(size)
        val after = pages.after(cursor, filters)?.let(::afterRow)
        val rows =
            selectDocument(DSL.and(listOfNotNull(status?.let { DOCUMENT.STATUS.eq(it.name) } ?: incomingFiles, after)))
                .orderBy(DOCUMENT.RECEIVED_AT.desc(), DOCUMENT.ID.desc())
                .limit(pages.fetchSize(pageSize))
                .fetch(::map)
        return pages.page(rows, pageSize, filters) { mapOf(RECEIVED_AT to it.receivedAt.toString(), ID to it.id.toString()) }
    }

    /** Rows after the cursor's; a signed cursor of another list decodes too, so its keys are checked. */
    private fun afterRow(position: Map<String, String>): Condition {
        val receivedAt = position[RECEIVED_AT]?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() }
        val id = position[ID]?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (receivedAt == null || id == null) throw InvalidCursorException("The cursor is not one of the document list")
        return DSL.row(DOCUMENT.RECEIVED_AT, DOCUMENT.ID).lt(receivedAt, id)
    }

    fun setStatus(
        id: DocumentId,
        status: DocumentStatus,
        error: String?,
    ) {
        dsl
            .update(DOCUMENT)
            .set(DOCUMENT.STATUS, status.name)
            .set(DOCUMENT.LAST_ERROR, error)
            .set(DOCUMENT.UPDATED_AT, clock.instant().utc())
            .where(DOCUMENT.ID.eq(id.value))
            .execute()
    }

    /** Documents after [after] in id order (UUIDv7: arrival order); from the first when [after] is null. */
    fun originalsAfter(
        after: DocumentId?,
        limit: Int,
    ): List<StoredOriginal> =
        dsl
            .select(DOCUMENT.ID, DOCUMENT.FILE_NAME, DOCUMENT.STORAGE_KEY)
            .from(DOCUMENT)
            .where(after?.let { DOCUMENT.ID.gt(it.value) } ?: DSL.noCondition())
            .orderBy(DOCUMENT.ID)
            .limit(limit)
            .fetch { r ->
                StoredOriginal(
                    DocumentId(checkNotNull(r.value1()) { "id is null" }),
                    r.value2(),
                    checkNotNull(r.value3()) { "storage_key is null" },
                )
            }

    private fun selectDocument(condition: Condition) =
        dsl
            .select(DOCUMENT.fields().toList())
            .from(DOCUMENT)
            .where(condition)

    private fun map(r: Record) =
        Document(
            id = DocumentId(checkNotNull(r[DOCUMENT.ID]) { "id is null" }),
            sha256 = checkNotNull(r[DOCUMENT.SHA256]) { "sha256 is null" },
            source = DocumentSource.valueOf(checkNotNull(r[DOCUMENT.SOURCE]) { "source is null" }),
            fileName = r[DOCUMENT.FILE_NAME],
            mimeType = checkNotNull(r[DOCUMENT.MIME_TYPE]) { "mime_type is null" },
            sizeBytes = checkNotNull(r[DOCUMENT.SIZE_BYTES]) { "size_bytes is null" },
            storageKey = checkNotNull(r[DOCUMENT.STORAGE_KEY]) { "storage_key is null" },
            emailFrom = r[DOCUMENT.EMAIL_FROM],
            emailSubject = r[DOCUMENT.EMAIL_SUBJECT],
            status = DocumentStatus.valueOf(checkNotNull(r[DOCUMENT.STATUS]) { "status is null" }),
            extractionAttempts = checkNotNull(r[DOCUMENT.ATTEMPTS]) { "attempts is null" },
            lastError = r[DOCUMENT.LAST_ERROR],
            receivedAt = checkNotNull(r[DOCUMENT.RECEIVED_AT]) { "received_at is null" }.inUtc(),
            invoiceId = null,
            filingId = null,
            filingRole = null,
        )

    private companion object {
        /** The unfiltered list is the incoming files: a tax return's documents are kept with the return. */
        val incomingFiles: Condition = DOCUMENT.STATUS.ne(DocumentStatus.FILING.name)

        /** The cursor's sort key parts. */
        const val RECEIVED_AT = "receivedAt"
        const val ID = "id"
    }
}
