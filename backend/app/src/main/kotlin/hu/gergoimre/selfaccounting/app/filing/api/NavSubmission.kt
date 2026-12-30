package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import io.swagger.v3.oas.annotations.media.Schema
import java.time.OffsetDateTime

/**
 * Where one document of a NAV submission stands. PREPARING → PROCESSING → READY (NAV checked it:
 * `FINISHED`) → SUBMITTING → SUBMITTED, only on the owner's command; SUBMITTING → SUBMIT_UNCONFIRMED
 * when NAV gave no answer; SUBMITTED → PENDING_AUTHORIZATION or EBEV_READY. BLOCKED: the documents
 * could not be built; ABORTED: NAV's check failed; EXPIRED: NAV dropped the checked return after 30
 * days; GAVE_UP: NAV could not be reached or refused the technical user; SKIPPED: the owner files by hand.
 */
enum class NavSubmissionState {
    BLOCKED,
    PREPARING,
    PROCESSING,
    READY,
    SUBMITTING,
    SUBMITTED,
    SUBMIT_UNCONFIRMED,
    PENDING_AUTHORIZATION,
    EBEV_READY,
    ABORTED,
    EXPIRED,
    GAVE_UP,
    SKIPPED,
    ;

    /** NAV has the return filed (or may have: unconfirmed); it can no longer be skipped. */
    val filedOrFiling: Boolean get() = this in setOf(SUBMITTING, SUBMITTED, SUBMIT_UNCONFIRMED, PENDING_AUTHORIZATION, EBEV_READY)
}

/** The two documents of a VAT return over eÁFA M2M. */
enum class NavDocument { VAT_DECLARATION, A60 }

/** How the owner gave the submit command. */
enum class NavSubmitChannel { WEB, TELEGRAM }

@Schema(description = "One of NAV's messages on the checked return, with the invoice of the analytics line it points at")
data class NavMessage(
    @field:Schema(description = "ERROR, WARN or INFO") val level: String,
    val code: String?,
    val text: String?,
    @field:Schema(description = "The analytics line NAV points at, from 1") val line: Int?,
    val invoiceId: InvoiceId?,
    val invoiceNumber: String?,
)

@Schema(description = "One document of a NAV submission: the VAT return's analytics or the A60")
data class NavSubmissionDocument(
    val document: NavDocument,
    val state: NavSubmissionState,
    @field:Schema(description = "BASE, SELF_CHECK or CORRECTION") val method: String,
    val navCorrection: Boolean,
    val navVersion: Int?,
    @field:Schema(description = "NAV's processing ID (declarationProcessingId)") val processingId: String?,
    @field:Schema(description = "NAV's own status code, e.g. FINISHED") val navStatus: String?,
    @field:Schema(description = "PENDING_MULTIPLE_APPROVALS, PENDING_AUTHORIZATION or EBEV_READY") val ebevStatus: String?,
    @field:Schema(description = "NAV's long-run check: POST_EVALUATOR_PROCESSING, POST_EVALUATED, …") val longRunWarning: String?,
    @field:Schema(description = "When NAV finished checking it (FINISHED)") val readyAt: OffsetDateTime?,
    @field:Schema(description = "When NAV drops the checked, unsubmitted return (30 days after its check)") val expiresAt: OffsetDateTime?,
    val issues: List<Issue>,
    val messages: List<NavMessage>,
    @field:Schema(description = "The XML sent to NAV, as a document of the app") val xmlDocumentId: DocumentId?,
    @field:Schema(description = "The uppercase SHA3-512 of that XML, as NAV received it") val xmlSha3: String?,
    @field:Schema(
        description = "How many analytics lines the VAT return XML has; 0 for the A60, whose partner lines are the filing's A60 lines",
    ) val lineCount: Int,
    @field:Schema(description = "The summary sent, in thousand forints") val summary: DeclarationSummaryFigures?,
    @field:Schema(description = "The summary NAV returned when it filed the return, in thousand forints") val navSummary:
        DeclarationSummaryFigures?,
    val commandedBy: String?,
    val commandChannel: NavSubmitChannel?,
    val commandedAt: OffsetDateTime?,
    val submittedAt: OffsetDateTime?,
    @field:Schema(description = "NAV's receipt (BEVFELD), as a document of the app") val receiptDocumentId: DocumentId?,
    @field:Schema(description = "Why the last attempt to reach NAV failed, while one is retried or given up") val lastError: String?,
)

@Schema(description = "NAV submission of a filing version: whether it is offered, its documents and what the owner can do next")
data class NavSubmissionView(
    @field:Schema(description = "NAV submission is set up (EAFA_BASE_URL)") val enabled: Boolean,
    @field:Schema(description = "Why this version is not offered for NAV submission; null when it is") val notOffered: Text?,
    val documents: List<NavSubmissionDocument>,
    @field:Schema(description = "The submit command can be given now (approved and checked by NAV)") val canSubmit: Boolean,
    @field:Schema(description = "Only the A60 is left to submit, the VAT return went through") val canSubmitA60Only: Boolean,
    val canSkip: Boolean,
    val canUndoSkip: Boolean,
    @field:Schema(description = "\"Check with NAV again\": a new upload after an expiry, a failure or a fix") val canRecheck: Boolean,
)
