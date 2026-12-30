package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChange
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaSubmissions
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Records a return the owner submitted by hand (FilingService.markSubmitted): NAV's érkeztetési szám
 * (required; its format is not published, so it is kept as typed) and, optionally, the receipt PDF as
 * a stored document.
 */
@Component
class FilingSubmissions(
    private val repo: FilingRepository,
    private val documents: DocumentService,
    private val navSubmissions: EafaSubmissions,
    private val audit: AuditLog,
    private val figures: FilingFigures,
    private val clock: Clock,
) {
    fun markSubmitted(
        filing: Filing,
        submissionRef: String?,
        actor: String,
        receipt: IncomingFile?,
        expectedRowVersion: Int?,
    ): Filing {
        val id = filing.id
        val ref = submissionRef(filing, submissionRef)
        if (filing.state != FilingState.APPROVED) {
            throw FilingError.NOT_APPROVED.exception(filing.labelParams("state" to filing.state))
        }
        val receiptId = receipt?.let { storeReceipt(it, actor) }
        val ok = repo.submit(id, setOf(FilingState.APPROVED), ref, receiptId, expectedRowVersion)
        requireUpdated(ok, expectedRowVersion) {
            throw FilingError.NOT_APPROVED.exception(filing.labelParams("state" to repo.existing(id).state))
        }
        // The self-revision replaces the earlier submission as the valid return for the period.
        filing.revisesFilingId?.let {
            repo.setState(it, FilingState.SUPERSEDED)
            figures.changed(FilingFiguresChange.SUBMITTED)
        }
        // Filed by hand: the app no longer sends this version to NAV.
        navSubmissions.filedByHand(id)
        audit.record(actor, AuditAction.FILING_SUBMITTED, "filing", id, mapOf("submissionRef" to ref, "receiptDocumentId" to receiptId))
        return repo.existing(id)
    }

    /** Marks [filing] paid by hand ([amount], else what it owes), while it is at the version read. */
    fun markPaid(
        filing: Filing,
        amount: Money?,
        actor: String,
    ): Filing {
        val paid = amount ?: filing.payableHuf ?: throw FilingError.AMOUNT_REQUIRED.exception()
        if (paid.isNegative) throw FilingError.AMOUNT_NEGATIVE.exception()
        if (!repo.markPaid(filing.id, paid, clock.instant(), filing.rowVersion)) IfMatch.lostRace(filing.rowVersion)
        audit.record(actor, AuditAction.FILING_PAID, "filing", filing.id, mapOf("amount" to paid.amount))
        figures.changed(FilingFiguresChange.PAID)
        return repo.existing(filing.id)
    }

    private fun submissionRef(
        filing: Filing,
        typed: String?,
    ): String {
        val ref = typed?.trim()?.takeIf { it.isNotEmpty() } ?: throw FilingError.SUBMISSION_REF_REQUIRED.exception(filing.labelParams())
        if (ref.length > MAX_SUBMISSION_REF) throw FilingError.SUBMISSION_REF_TOO_LONG.exception("max" to MAX_SUBMISSION_REF)
        return ref
    }

    private fun storeReceipt(
        file: IncomingFile,
        actor: String,
    ): DocumentId {
        val stored = documents.store(file, DocumentSource.UPLOAD, null, actor, kind = RECEIPTS, initialStatus = DocumentStatus.FILING)
        if (stored.document.mimeType != PDF) throw FilingError.RECEIPT_NOT_PDF.exception("type" to stored.document.mimeType)
        return stored.document.id
    }

    companion object {
        /** The storage folder of filing receipts, beside the invoices' and the statements'. */
        const val RECEIPTS = "filing-receipts"

        private const val MAX_SUBMISSION_REF = 64
        private const val PDF = "application/pdf"
    }
}
