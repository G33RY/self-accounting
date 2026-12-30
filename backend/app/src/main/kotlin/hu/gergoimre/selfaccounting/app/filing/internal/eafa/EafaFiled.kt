package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.NavDocument
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChange
import hu.gergoimre.selfaccounting.app.filing.internal.FilingFigures
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.existing
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * Records what NAV reports filed: the row SUBMITTED with NAV's summary and BEVFELD receipt, and for
 * the VAT return the filing SUBMITTED under NAV's processing ID, the version it revises SUPERSEDED as
 * a hand-filed one is. Used by the owner's command and by the status query that settles an
 * unconfirmed one; a row already recorded is left as it is.
 */
@Component
class EafaFiled(
    private val repo: EafaSubmissionRepository,
    private val filings: FilingRepository,
    private val figures: FilingFigures,
    private val documents: DocumentService,
    private val notices: EafaNotices,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    fun record(
        row: EafaRow,
        navSummary: DeclarationSummaryFigures?,
        bevfeld: ByteArray?,
    ) {
        val receipt = bevfeld?.let { store(it, "bevfeld-${row.processingId}.xml") }
        val recorded =
            checkNotNull(
                tx.execute {
                    val moved = repo.submitted(row.id, FILING_STATES, navSummary, receipt)
                    if (moved && row.document == NavDocument.VAT_DECLARATION) fileTheFiling(row, receipt)
                    moved
                },
            )
        if (!recorded) return
        val filed = repo.get(row.id)
        audit.record(
            filed.commandActor ?: Actor.SYSTEM,
            AuditAction.EAFA_SUBMITTED,
            "filing",
            row.filingId,
            mapOf("document" to row.document, "processingId" to row.processingId, "navSummary" to navSummary),
        )
        notices.submitted(filings.existing(row.filingId), filed)
    }

    /** A BEVFELD receipt that came later than the submission. */
    fun attachReceipt(
        row: EafaRow,
        bevfeld: ByteArray,
    ) {
        val receipt = store(bevfeld, "bevfeld-${row.processingId}.xml")
        repo.receipt(row.id, receipt)
        if (row.document == NavDocument.VAT_DECLARATION) filings.attachReceipt(row.filingId, receipt)
    }

    /** Stores an XML sent to or received from NAV as a document of its return, never read as an invoice. */
    fun store(
        xml: ByteArray,
        fileName: String,
    ): DocumentId =
        documents
            .store(
                IncomingFile(xml, fileName, XML),
                DocumentSource.NAV,
                null,
                Actor.SYSTEM,
                kind = KIND,
                initialStatus = DocumentStatus.FILING,
            ).document.id

    private fun fileTheFiling(
        row: EafaRow,
        receipt: DocumentId?,
    ) {
        val filing = filings.existing(row.filingId)
        if (!filings.submit(filing.id, setOf(FilingState.APPROVED), checkNotNull(row.processingId), receipt)) return
        filing.revisesFilingId?.let { filings.setState(it, FilingState.SUPERSEDED) }
        figures.changed(FilingFiguresChange.SUBMITTED)
    }

    companion object {
        /** The storage folder of the XML sent to NAV and its receipts. */
        const val KIND = "eafa"
        private const val XML = "application/xml"

        /** The states a row can be found filed from: commanded, unconfirmed, or filed in eÁFA's own web meanwhile. */
        val FILING_STATES =
            setOf(
                NavSubmissionState.SUBMITTING,
                NavSubmissionState.SUBMIT_UNCONFIRMED,
                NavSubmissionState.PROCESSING,
                NavSubmissionState.READY,
            )
    }
}
