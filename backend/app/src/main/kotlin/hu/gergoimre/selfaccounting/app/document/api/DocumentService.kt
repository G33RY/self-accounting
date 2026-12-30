package hu.gergoimre.selfaccounting.app.document.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.internal.DocumentRepository
import hu.gergoimre.selfaccounting.app.document.internal.NewDocument
import hu.gergoimre.selfaccounting.app.document.internal.StorageIntegrity
import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

enum class DocumentSource { EMAIL, UPLOAD, NAV }

/**
 * EXTRACTION_FAILED: every extraction attempt failed; the owner enters the invoice by hand. FILING: a
 * document of a tax return (a receipt, the accountant's return), kept with it and never read as an
 * invoice; it is no incoming file.
 */
enum class DocumentStatus { RECEIVED, EXTRACTED, NEEDS_REVIEW, LINKED, IGNORED, EXTRACTION_FAILED, FILING }

data class Document(
    val id: DocumentId,
    val sha256: String,
    val source: DocumentSource,
    val fileName: String?,
    val mimeType: String,
    val sizeBytes: Long,
    val storageKey: String,
    val emailFrom: String?,
    val emailSubject: String?,
    val status: DocumentStatus,
    /** Failed extraction attempts so far. */
    val extractionAttempts: Int,
    val lastError: String?,
    val receivedAt: OffsetDateTime,
    /** The invoice this document belongs to, once one exists (the invoice module's id). */
    val invoiceId: UUID?,
    /** The tax return a FILING document belongs to (the filing module's id), when one points to it. */
    val filingId: UUID?,
    /** Which of that return's documents it is. */
    val filingRole: FilingDocumentRole?,
)

data class IncomingFile(
    val bytes: ByteArray,
    val fileName: String?,
    val declaredType: String?,
)

data class EmailOrigin(
    val from: String?,
    val subject: String?,
    val messageId: String?,
)

data class StoreResult(
    val document: Document,
    val duplicate: Boolean,
)

/** Thrown for a file type the app does not keep (it is reported back, not stored). */
class UnsupportedFileException(
    declaredType: String?,
    fileName: String?,
) : AppException(
        DocumentError.UNSUPPORTED_TYPE,
        Catalog.text(DocumentError.UNSUPPORTED_TYPE.code, "type" to declaredType, "fileName" to fileName),
    )

/** A document's stored original is gone (404): a retention incident, raised as a critical alert where it is found. */
class StoredFileMissingException(
    id: DocumentId,
    key: String,
    cause: Throwable? = null,
) : AppException(DocumentError.FILE_MISSING, Catalog.text(DocumentError.FILE_MISSING.code, "id" to id, "key" to key), cause)

/**
 * Original files: stored once per content hash (the same PDF mailed twice is one document), the
 * bytes in [DocumentStorage], the metadata here.
 */
@Service
class DocumentService(
    private val documents: DocumentRepository,
    private val invoices: InvoicesFromDocuments,
    private val filings: FilingsOfDocuments,
    private val storage: DocumentStorage,
    private val audit: AuditLog,
    private val clock: Clock,
    private val integrity: StorageIntegrity,
) {
    /**
     * Stores [file] once by content. A document waiting for extraction is RECEIVED; a tax return's
     * document is stored FILING under its own [kind] folder, so it is never read.
     */
    fun store(
        file: IncomingFile,
        source: DocumentSource,
        origin: EmailOrigin?,
        actor: String,
        kind: String? = null,
        initialStatus: DocumentStatus = DocumentStatus.RECEIVED,
    ): StoreResult {
        val mime =
            FileTypes.detect(file.bytes, file.fileName, file.declaredType)
                ?: throw UnsupportedFileException(file.declaredType, file.fileName)
        val sha = sha256Hex(file.bytes)
        findBySha(sha)?.let { return StoreResult(it, duplicate = true) }

        val key = DocumentStorage.key(kind, LocalDate.now(clock), sha)
        storage.put(key, file.bytes, mime)
        val id =
            documents.insert(
                NewDocument(
                    id = Ids.newId(clock),
                    sha256 = sha,
                    source = source,
                    fileName = file.fileName?.take(MAX_FILE_NAME_LENGTH),
                    mimeType = mime,
                    sizeBytes = file.bytes.size.toLong(),
                    storageKey = key,
                    origin = origin,
                    status = initialStatus,
                    // A RECEIVED document is due for extraction at once (docs/spring-platform-adoption.md §5.4).
                    dueForExtraction = initialStatus == DocumentStatus.RECEIVED,
                ),
            )
                // A concurrent request stored the same bytes between the lookup and the insert.
                ?: return StoreResult(
                    checkNotNull(findBySha(sha)) { "document $sha vanished after a conflicting insert" },
                    duplicate = true,
                )
        audit.record(
            actor,
            AuditAction.DOCUMENT_RECEIVED,
            "document",
            id,
            mapOf("source" to source.name, "fileName" to file.fileName, "sha256" to sha),
        )
        return StoreResult(get(id), duplicate = false)
    }

    fun get(id: DocumentId): Document = documents.find(id)?.let(::withInvoice) ?: throw DocumentError.NOT_FOUND.exception("id" to id)

    /** One page of the documents in [status] (every incoming file when null: no FILING one), newest received first. */
    fun page(
        status: DocumentStatus?,
        cursor: String?,
        size: Int,
    ): PageResponse<Document> = documents.page(status, cursor, size).let { PageResponse(withInvoices(it.items), it.nextCursor) }

    /** [StoredFileMissingException] (and one critical alert) when the original is gone from storage. */
    fun content(id: DocumentId): Pair<Document, ByteArray> {
        val doc = get(id)
        val bytes =
            try {
                storage.get(doc.storageKey)
            } catch (e: StoredObjectMissingException) {
                integrity.reportMissing(doc.id, doc.fileName, doc.storageKey)
                throw StoredFileMissingException(doc.id, e.key, e)
            }
        return doc to bytes
    }

    fun setStatus(
        id: DocumentId,
        status: DocumentStatus,
        error: String? = null,
    ) = documents.setStatus(id, status, error)

    private fun findBySha(sha: String): Document? = documents.findBySha(sha)?.let(::withInvoice)

    private fun withInvoice(document: Document): Document = withInvoices(listOf(document)).single()

    private fun withInvoices(list: List<Document>): List<Document> {
        val invoiceIds = invoices.invoiceIdsOf(list.map { it.id })
        val ofFilings = filings.filingsOf(list.filter { it.status == DocumentStatus.FILING }.map { it.id })
        return list.map {
            it.copy(
                invoiceId = invoiceIds[it.id],
                filingId = ofFilings[it.id]?.filingId,
                filingRole = ofFilings[it.id]?.role,
            )
        }
    }

    private companion object {
        /** The longest file name kept; a longer one is cut. */
        const val MAX_FILE_NAME_LENGTH = 255
    }
}
