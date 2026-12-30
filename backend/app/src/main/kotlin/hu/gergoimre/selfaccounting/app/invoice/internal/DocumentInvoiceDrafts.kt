package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.invoice.api.ByHandDraft
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceError
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceKeys
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock

/** Invoice drafts from stored documents: Claude's reading, or an empty one the owner fills in by hand. */
@Component
class DocumentInvoiceDrafts(
    private val repo: Invoices,
    private val documents: DocumentService,
    private val classifier: InvoiceClassifier,
    private val review: InvoiceReview,
    private val forints: InvoiceForints,
    private val questions: QuestionService,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    /**
     * Stores a draft read from a document. If the same invoice is already known (e.g. from NAV), the
     * document is linked to it instead and no second invoice is created.
     */
    fun fromDocument(
        data: InvoiceData,
        actor: String,
    ): InvoiceId {
        val documentId = requireNotNull(data.documentId)
        // The owner chose to enter it by hand while it was being read: their draft is the document's one invoice.
        documents.get(documentId).invoiceId?.let { return InvoiceId(it) }
        val key =
            InvoiceKeys.dedupeKey(
                data.direction,
                data.invoiceNumber,
                data.supplierTaxNumber,
                data.supplierEuVatNumber,
                data.supplierName,
            )
        val id = tx.execute { repo.insert(InvoiceId(Ids.newId(clock)), data, key, InvoiceStatus.NEEDS_REVIEW) }
        if (id == null) {
            // The insert yields nothing only when an invoice with the same dedupe key exists.
            val existing = checkNotNull(key?.let(repo::findIdByDedupeKey)) { "no invoice has the dedupe key the insert collided on" }
            // Claude's reading of the same invoice stays next to NAV's (or the first document's) for comparison.
            data.extractionJson?.let { repo.setExtractionOnce(existing, it) }
            repo.save(
                repo.existing(existing).copy(claudeValues = data.claudeValues, extractionMeta = data.extractionMeta),
                withLines = false,
            )
            linkDocument(existing, documentId)
            documents.setStatus(documentId, DocumentStatus.LINKED)
            audit.record(actor, AuditAction.DOCUMENT_LINKED_TO_EXISTING_INVOICE, "invoice", existing, mapOf("documentId" to documentId))
            return existing
        }
        forints.refresh(id)
        documents.setStatus(documentId, DocumentStatus.EXTRACTED)
        audit.record(actor, AuditAction.INVOICE_DRAFT, "invoice", id, mapOf("documentId" to documentId, "source" to data.source.name))
        classifier.linkAndClassify(id)
        review.announce(repo.existing(id))
        return id
    }

    /** An empty draft for the owner to fill in by hand, with a question pointing at it. */
    fun manual(
        documentId: DocumentId,
        source: InvoiceSourceKind,
        reason: Text,
        actor: String,
    ): InvoiceId {
        val doc = documents.get(documentId)
        doc.invoiceId?.let { return InvoiceId(it) }
        val draft =
            InvoiceData(direction = InvoiceDirection.INBOUND, source = source, documentId = documentId, verification = Verification.MANUAL)
        // Without a dedupe key the insert cannot collide, so it always yields the new id.
        val id = checkNotNull(repo.insert(InvoiceId(Ids.newId(clock)), draft, null, InvoiceStatus.NEEDS_REVIEW))
        documents.setStatus(documentId, DocumentStatus.NEEDS_REVIEW, reason.english)
        audit.record(
            actor,
            AuditAction.INVOICE_MANUAL_DRAFT,
            "invoice",
            id,
            mapOf(
                "documentId" to documentId,
                "reason" to AuditLog.text(reason),
            ),
        )
        questions.ask(
            kind = QuestionKind.MANUAL_ENTRY,
            text = Catalog.text("question.MANUAL_ENTRY", "document" to (doc.fileName ?: "–")),
            details = listOf(reason),
            dedupeKey = "manual-entry:document:$documentId",
            subjectType = "invoice",
            subjectId = id,
        )
        return id
    }

    /**
     * The owner starts an invoice by hand from its file: stored without being queued for reading, with
     * an empty draft to fill in. The same file again answers the draft (or invoice) already made from it.
     */
    fun byHand(
        file: IncomingFile,
        actor: String,
    ): ByHandDraft {
        val doc = documents.store(file, DocumentSource.UPLOAD, null, actor, initialStatus = DocumentStatus.NEEDS_REVIEW).document
        if (doc.status == DocumentStatus.FILING) throw InvoiceError.BY_HAND_FILING_DOCUMENT.exception("fileName" to doc.fileName)
        val source = if (doc.source == DocumentSource.EMAIL) InvoiceSourceKind.EMAIL else InvoiceSourceKind.UPLOAD
        return ByHandDraft(manual(doc.id, source, Catalog.text("manualDraft.ownerChoseByHand"), actor), doc.id)
    }

    private fun linkDocument(
        invoiceId: InvoiceId,
        documentId: DocumentId,
    ) {
        val invoice = repo.existing(invoiceId)
        if (invoice.documentId == null) repo.save(invoice.copy(documentId = documentId), withLines = false)
    }
}
