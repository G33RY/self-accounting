package hu.gergoimre.selfaccounting.app.document.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Service

data class IntegrityResult(
    val checked: Int,
    val missing: Int,
)

/**
 * Documents are kept for 8 years, so a document whose stored original is gone is a critical alert,
 * one per document, whether a download finds it or the daily check does. The check goes through
 * the document table at most [BATCH] rows a run, continuing where the last run stopped, so a large
 * table is covered over several days without one long run.
 */
@Service
class StorageIntegrity(
    private val documents: DocumentRepository,
    private val storage: DocumentStorage,
    private val alerts: AlertService,
    private val state: StorageCheckStateRepository,
) {
    /** Raises the one critical alert about document [id]'s missing original (deduplicated per document). */
    fun reportMissing(
        id: DocumentId,
        fileName: String?,
        key: String,
    ) {
        alerts.raise(
            "DOCUMENT_FILE_MISSING",
            Severity.CRITICAL,
            Catalog.text("alert.DOCUMENT_FILE_MISSING", "id" to id, "fileName" to (fileName ?: "–"), "key" to key),
            "document-file-missing:$id",
            subjectType = "document",
            subjectId = id,
        )
    }

    fun check(limit: Int = BATCH): IntegrityResult {
        val after = state.cursor()
        val rows =
            documents.originalsAfter(after, limit).ifEmpty {
                if (after != null) documents.originalsAfter(null, limit) else emptyList()
            }
        var missing = 0
        for (row in rows) {
            if (storage.exists(row.key)) continue
            missing++
            reportMissing(row.id, row.fileName, row.key)
        }
        rows.lastOrNull()?.let { state.setCursor(it.id) }
        return IntegrityResult(rows.size, missing)
    }

    companion object {
        const val BATCH = 500
    }
}
