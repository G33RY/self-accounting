package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.document.api.Document
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.FileTypes
import hu.gergoimre.selfaccounting.app.document.api.StorageException
import hu.gergoimre.selfaccounting.app.document.api.StoredFileMissingException
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Service
import java.time.Duration

data class ExtractionRun(
    val processed: Int,
    val drafts: Int,
    val manual: Int,
    val failed: Int,
)

/**
 * Turns received documents into invoice drafts, as the `extraction` sweep. Each document is retried
 * work ([ExtractionAttempts]); after the last attempt, or without an API key, or for a file Claude
 * cannot read (XML, HEIC), the owner fills it in by hand.
 */
@Service
class ExtractionService(
    private val documents: DocumentService,
    private val extractor: InvoiceExtractor,
    private val invoices: InvoiceService,
    private val mapping: ExtractedInvoices,
    private val questions: QuestionService,
    private val attempts: ExtractionAttempts,
    private val alerts: AlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** The documents due now, each claimed for the length of one sweep so no other sweep takes it. */
    fun processPending(): ExtractionRun {
        val due = attempts.claimDue()
        var drafts = 0
        var manual = 0
        var failed = 0
        for (id in due) {
            val doc = documents.get(id)
            val outcome = process(doc)
            when (outcome) {
                Outcome.DRAFT -> drafts++
                Outcome.MANUAL -> manual++
                Outcome.RETRY, Outcome.GAVE_UP -> failed++
            }
            if (outcome == Outcome.DRAFT || outcome == Outcome.MANUAL) attempts.succeeded(id)
        }
        return ExtractionRun(due.size, drafts, manual, failed)
    }

    /** RETRY: due again later; GAVE_UP: the last attempt failed and the owner enters it by hand. */
    private enum class Outcome { DRAFT, MANUAL, RETRY, GAVE_UP }

    private fun process(doc: Document): Outcome {
        val source = if (doc.source == DocumentSource.EMAIL) InvoiceSourceKind.EMAIL else InvoiceSourceKind.UPLOAD
        val unreadable =
            when {
                !FileTypes.isExtractable(doc.mimeType) -> Catalog.text("manualDraft.unreadableType", "type" to doc.mimeType)
                !extractor.enabled -> Catalog.text("manualDraft.extractionNotConfigured")
                else -> null
            }
        if (unreadable != null) {
            invoices.createManualDraft(doc.id, source, unreadable, Actor.SYSTEM)
            return Outcome.MANUAL
        }
        return readAndDraft(doc, source)
    }

    /** Claude's reading of [doc] as an invoice draft, or a question when it is not an invoice. */
    private fun readAndDraft(
        doc: Document,
        source: InvoiceSourceKind,
    ): Outcome {
        val extracted = extract(doc).getOrElse { return failedAttempt(doc, source, it.message) }
        if (!extracted.isInvoice) return askNotInvoice(doc, extracted.documentKind)
        invoices.createFromDocument(mapping.toInvoiceData(doc.id, source, extracted), Actor.SYSTEM)
        return Outcome.DRAFT
    }

    /** Claude's reading of the stored file; a failure worth another attempt is returned, not thrown. */
    private fun extract(doc: Document): Result<ExtractedInvoice> =
        try {
            Result.success(extractor.extract(documents.content(doc.id).second, doc.mimeType))
        } catch (e: ExtractionException) {
            Result.failure(e)
        } catch (e: StorageException) {
            Result.failure(e)
        } catch (e: StoredFileMissingException) {
            Result.failure(e)
        }

    private fun askNotInvoice(
        doc: Document,
        documentKind: String?,
    ): Outcome {
        documents.setStatus(doc.id, DocumentStatus.NEEDS_REVIEW, "not an invoice: $documentKind")
        questions.ask(
            kind = QuestionKind.DOCUMENT_NOT_INVOICE,
            text =
                Catalog.text(
                    "question.DOCUMENT_NOT_INVOICE",
                    "document" to (doc.fileName ?: "–"),
                    "kind" to (documentKind ?: "–"),
                ),
            options =
                listOf(
                    QuestionOption(IGNORE, "option.DOCUMENT_NOT_INVOICE.IGNORE"),
                    QuestionOption(MANUAL, "option.DOCUMENT_NOT_INVOICE.MANUAL"),
                ),
            dedupeKey = "not-invoice:document:${doc.id}",
            subjectType = "document",
            subjectId = doc.id,
        )
        return Outcome.MANUAL
    }

    private fun failedAttempt(
        doc: Document,
        source: InvoiceSourceKind,
        error: String?,
    ): Outcome {
        log.warn("Extraction of document {} failed (attempt {}): {}", doc.id, doc.extractionAttempts + 1, error)
        val decision = attempts.failed(doc.id, error)
        if (decision != RetryDecision.GiveUp) return Outcome.RETRY
        val attempts = doc.extractionAttempts + 1
        invoices.createManualDraft(doc.id, source, Catalog.text("manualDraft.extractionFailed", "attempts" to attempts), Actor.SYSTEM)
        documents.setStatus(doc.id, DocumentStatus.EXTRACTION_FAILED, error)
        alerts.raise(
            code = "EXTRACTION_FAILED",
            severity = Severity.WARNING,
            text = Catalog.text("alert.EXTRACTION_FAILED", "document" to (doc.fileName ?: "–"), "attempts" to attempts),
            dedupeKey = "extraction-failed:${doc.id}",
            subjectType = "document",
            subjectId = doc.id,
        )
        return Outcome.GAVE_UP
    }

    @ApplicationModuleListener
    fun onAnswer(event: QuestionAnswered) {
        if (event.kind != QuestionKind.DOCUMENT_NOT_INVOICE || event.subjectId == null) return
        val doc = documents.get(DocumentId(event.subjectId))
        when (event.answer) {
            IGNORE -> {
                documents.setStatus(doc.id, DocumentStatus.IGNORED)
            }

            MANUAL -> {
                invoices.createManualDraft(
                    doc.id,
                    if (doc.source == DocumentSource.EMAIL) InvoiceSourceKind.EMAIL else InvoiceSourceKind.UPLOAD,
                    Catalog.text("manualDraft.ownerSaysInvoice"),
                    event.actor,
                )
            }
        }
    }

    companion object {
        const val IGNORE = "IGNORE"
        const val MANUAL = "MANUAL"
        const val JOB = "extraction"
        val SWEEP_TIMEOUT: Duration = Duration.ofMinutes(15)
    }
}
