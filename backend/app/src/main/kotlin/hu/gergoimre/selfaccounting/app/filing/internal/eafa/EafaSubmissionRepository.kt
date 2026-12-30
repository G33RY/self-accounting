package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.NavDocument
import hu.gergoimre.selfaccounting.app.filing.api.NavMessage
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmitChannel
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.EafaSubmissionRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.EAFA_SUBMISSION
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.UpdateSetMoreStep
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID

/** One row of `eafa_submission`: one document of one filing version on its way to NAV. */
data class EafaRow(
    val id: UUID,
    val filingId: FilingId,
    val document: NavDocument,
    val method: String,
    val navCorrection: Boolean,
    val barCode: String?,
    val referenceProcessingId: String?,
    val referenceIndex: Int?,
    val state: NavSubmissionState,
    val stateBeforeSkip: NavSubmissionState?,
    val navVersion: Int?,
    val uploadId: String?,
    val processingId: String?,
    val navStatus: String?,
    val ebevStatus: String?,
    val longRunWarning: String?,
    val readyAt: OffsetDateTime?,
    val issues: List<Issue>,
    val messages: List<NavMessage>,
    val lineInvoices: List<LineInvoice>,
    val xmlDocumentId: DocumentId?,
    val xmlSha3: String?,
    val summary: DeclarationSummaryFigures?,
    val navSummary: DeclarationSummaryFigures?,
    val commandActor: String?,
    val commandChannel: NavSubmitChannel?,
    val commandConfirmation: String?,
    val commandAt: OffsetDateTime?,
    val submittedAt: OffsetDateTime?,
    val bevfeldDocumentId: DocumentId?,
    val attempts: Int,
    val nextAttemptAt: OffsetDateTime?,
    val lastError: String?,
)

/** The invoice of one uploaded analytics line. */
data class LineInvoice(
    val invoiceId: InvoiceId,
    val number: String,
)

/** One upload of a row's document. */
data class Upload(
    val version: Int,
    val uploadId: String,
    val xmlDocumentId: DocumentId,
    val xmlSha3: String,
    val summary: DeclarationSummaryFigures?,
    val lineInvoices: List<LineInvoice>,
)

/** What a new row starts as. */
data class EafaOpening(
    val document: NavDocument,
    val method: String,
    val referenceProcessingId: String?,
    val referenceIndex: Int?,
)

@Repository
class EafaSubmissionRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    private val sql = Statements(dsl, clock)

    /** Opens the rows of [filingId], due at once; an existing row of the same document is left as it is. */
    fun open(
        filingId: FilingId,
        openings: List<EafaOpening>,
    ) {
        val now = clock.instant().utc()
        for (o in openings) {
            dsl
                .insertInto(EAFA_SUBMISSION)
                .set(EAFA_SUBMISSION.ID, Ids.newId(clock))
                .set(EAFA_SUBMISSION.FILING_ID, filingId.value)
                .set(EAFA_SUBMISSION.DECLARATION_SCHEMA, o.document.name)
                .set(EAFA_SUBMISSION.METHOD, o.method)
                .set(EAFA_SUBMISSION.REFERENCE_PROCESSING_ID, o.referenceProcessingId)
                .set(EAFA_SUBMISSION.REFERENCE_INDEX, o.referenceIndex)
                .set(EAFA_SUBMISSION.STATE, NavSubmissionState.PREPARING.name)
                .set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, now)
                .set(EAFA_SUBMISSION.CREATED_AT, now)
                .set(EAFA_SUBMISSION.UPDATED_AT, now)
                .onConflictDoNothing()
                .execute()
        }
    }

    fun forFiling(filingId: FilingId): List<EafaRow> =
        dsl
            .selectFrom(EAFA_SUBMISSION)
            .where(EAFA_SUBMISSION.FILING_ID.eq(filingId.value))
            .orderBy(EAFA_SUBMISSION.DECLARATION_SCHEMA.desc())
            .fetch { it.toRow(json) }

    fun get(id: UUID): EafaRow =
        checkNotNull(dsl.selectFrom(EAFA_SUBMISSION).where(EAFA_SUBMISSION.ID.eq(id)).fetchOne { it.toRow(json) }) {
            "eafa_submission $id is gone"
        }

    /** Moves [id] to [to] only from one of [from]; false when its state changed meanwhile. */
    fun transition(
        id: UUID,
        from: Set<NavSubmissionState>,
        to: NavSubmissionState,
    ): Boolean = sql.transition(id, from, to) { it }

    /** Records the owner's command and moves READY → SUBMITTING in one statement: a second press finds no READY row. */
    fun claimForSubmit(
        id: UUID,
        actor: String,
        channel: NavSubmitChannel,
        confirmation: String,
    ): Boolean =
        sql.transition(id, setOf(NavSubmissionState.READY), NavSubmissionState.SUBMITTING) {
            it
                .set(EAFA_SUBMISSION.COMMAND_ACTOR, actor)
                .set(EAFA_SUBMISSION.COMMAND_CHANNEL, channel.name)
                .set(EAFA_SUBMISSION.COMMAND_CONFIRMATION, confirmation)
                .set(EAFA_SUBMISSION.COMMAND_AT, clock.instant().utc())
                .set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, null as OffsetDateTime?)
        }

    /** The XML of NAV version [version] was uploaded as [uploadId]; it still needs finalizing. */
    fun uploaded(
        id: UUID,
        upload: Upload,
    ) = sql.update(id) {
        it
            .set(EAFA_SUBMISSION.NAV_VERSION, upload.version)
            .set(EAFA_SUBMISSION.UPLOAD_ID, upload.uploadId)
            .set(EAFA_SUBMISSION.XML_DOCUMENT_ID, upload.xmlDocumentId.value)
            .set(EAFA_SUBMISSION.XML_SHA3, upload.xmlSha3)
            .set(EAFA_SUBMISSION.SUMMARY, upload.summary?.let(json::jsonb))
            .set(EAFA_SUBMISSION.LINE_INVOICES, json.jsonb(upload.lineInvoices))
            .set(EAFA_SUBMISSION.ISSUES, json.jsonb(emptyList<Issue>()))
    }

    /** NAV took the upload under [processingId]: PREPARING → PROCESSING, due for a status query at once. */
    fun processing(
        id: UUID,
        processingId: String,
    ): Boolean =
        sql.transition(id, setOf(NavSubmissionState.PREPARING), NavSubmissionState.PROCESSING) {
            it.set(EAFA_SUBMISSION.PROCESSING_ID, processingId).set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, clock.instant().utc())
        }

    /** The documents could not be built: PREPARING → BLOCKED with [issues], nothing due. */
    fun blocked(
        id: UUID,
        issues: List<Issue>,
    ): Boolean =
        sql.transition(id, setOf(NavSubmissionState.PREPARING), NavSubmissionState.BLOCKED) {
            it.set(EAFA_SUBMISSION.ISSUES, json.jsonb(issues)).set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, null as OffsetDateTime?)
        }

    /** What NAV's status query said. */
    fun checked(
        id: UUID,
        navStatus: String,
        longRunWarning: String?,
        messages: List<NavMessage>?,
    ) = sql.update(id) { step ->
        val withStatus = step.set(EAFA_SUBMISSION.NAV_STATUS, navStatus).set(EAFA_SUBMISSION.LONG_RUN_WARNING, longRunWarning)
        messages?.let { withStatus.set(EAFA_SUBMISSION.MESSAGES, json.jsonb(it)) } ?: withStatus
    }

    /** NAV finished checking: PROCESSING → READY at [readyAt]. */
    fun ready(
        id: UUID,
        readyAt: Instant,
    ): Boolean =
        sql.transition(id, setOf(NavSubmissionState.PROCESSING), NavSubmissionState.READY) {
            it.set(EAFA_SUBMISSION.READY_AT, readyAt.utc())
        }

    fun ebevStatus(
        id: UUID,
        ebev: String?,
    ) = sql.update(id) { it.set(EAFA_SUBMISSION.EBEV_STATUS, ebev) }

    /** NAV filed it: one of [from] → SUBMITTED, with NAV's summary and receipt, due for the eBEV status at once. */
    fun submitted(
        id: UUID,
        from: Set<NavSubmissionState>,
        navSummary: DeclarationSummaryFigures?,
        receipt: DocumentId?,
    ): Boolean {
        val now = clock.instant().utc()
        return sql.transition(id, from, NavSubmissionState.SUBMITTED) {
            it
                .set(EAFA_SUBMISSION.SUBMITTED_AT, now)
                .set(EAFA_SUBMISSION.NAV_STATUS, NavSubmissionState.SUBMITTED.name)
                .set(EAFA_SUBMISSION.NAV_SUMMARY, navSummary?.let(json::jsonb))
                .set(EAFA_SUBMISSION.BEVFELD_DOCUMENT_ID, receipt?.value)
                .set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, now)
                .set(EAFA_SUBMISSION.ATTEMPTS, 0)
                .set(EAFA_SUBMISSION.LAST_ERROR, null as String?)
        }
    }

    fun receipt(
        id: UUID,
        receipt: DocumentId,
    ) = sql.update(id) { it.set(EAFA_SUBMISSION.BEVFELD_DOCUMENT_ID, receipt.value) }

    fun lastError(
        id: UUID,
        error: String?,
    ) = sql.update(id) { it.set(EAFA_SUBMISSION.LAST_ERROR, error) }

    /** The owner skipped it (or filed by hand): [from] → SKIPPED, remembered for an undo, nothing due. */
    fun skip(
        id: UUID,
        from: NavSubmissionState,
    ): Boolean =
        sql.transition(id, setOf(from), NavSubmissionState.SKIPPED) {
            it.set(EAFA_SUBMISSION.STATE_BEFORE_SKIP, from.name).set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, null as OffsetDateTime?)
        }

    /** An undone skip: back to [back], due at [dueAt] (null: nothing to do). */
    fun unskip(
        id: UUID,
        back: NavSubmissionState,
        dueAt: Instant?,
    ): Boolean =
        sql.transition(id, setOf(NavSubmissionState.SKIPPED), back) {
            it.set(EAFA_SUBMISSION.STATE_BEFORE_SKIP, null as String?).set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, dueAt?.utc())
        }

    /** Back to PREPARING from [from] with everything of the earlier upload cleared, due at once. */
    fun restart(
        id: UUID,
        from: NavSubmissionState,
    ): Boolean =
        sql.transition(id, setOf(from), NavSubmissionState.PREPARING) {
            it
                .set(EAFA_SUBMISSION.UPLOAD_ID, null as String?)
                .set(EAFA_SUBMISSION.PROCESSING_ID, null as String?)
                .set(EAFA_SUBMISSION.NAV_VERSION, null as Int?)
                .set(EAFA_SUBMISSION.NAV_STATUS, null as String?)
                .set(EAFA_SUBMISSION.LONG_RUN_WARNING, null as String?)
                .set(EAFA_SUBMISSION.READY_AT, null as OffsetDateTime?)
                .set(EAFA_SUBMISSION.ISSUES, json.jsonb(emptyList<Issue>()))
                .set(EAFA_SUBMISSION.MESSAGES, json.jsonb(emptyList<NavMessage>()))
                .set(EAFA_SUBMISSION.ATTEMPTS, 0)
                .set(EAFA_SUBMISSION.LAST_ERROR, null as String?)
                .set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, clock.instant().utc())
        }

    /** Makes [id] NAV's requested correction of [correctedProcessingId] (a base return, index 1, NAV's [barCode]). */
    fun navCorrection(
        id: UUID,
        barCode: String,
        correctedProcessingId: String,
    ) = sql.update(id) {
        it
            .set(EAFA_SUBMISSION.METHOD, BASE)
            .set(EAFA_SUBMISSION.NAV_CORRECTION, true)
            .set(EAFA_SUBMISSION.BAR_CODE, barCode)
            .set(EAFA_SUBMISSION.REFERENCE_PROCESSING_ID, correctedProcessingId)
            .set(EAFA_SUBMISSION.REFERENCE_INDEX, 1)
    }

    /** A step worked and the row waits for NAV: looked at again at [at] (null: nothing more to do), its failures forgotten. */
    fun nextLook(
        id: UUID,
        at: Instant?,
    ) = sql.update(id) {
        it
            .set(EAFA_SUBMISSION.NEXT_ATTEMPT_AT, at?.utc())
            .set(EAFA_SUBMISSION.ATTEMPTS, 0)
            .set(EAFA_SUBMISSION.LAST_ERROR, null as String?)
    }

    /** The update statements of `eafa_submission`: each stamps `updated_at`; a transition applies only from the expected state. */
    private class Statements(
        private val dsl: DSLContext,
        private val clock: Clock,
    ) {
        fun transition(
            id: UUID,
            from: Set<NavSubmissionState>,
            to: NavSubmissionState,
            extra: (UpdateSetMoreStep<EafaSubmissionRecord>) -> UpdateSetMoreStep<EafaSubmissionRecord>,
        ): Boolean =
            extra(update().set(EAFA_SUBMISSION.STATE, to.name))
                .where(EAFA_SUBMISSION.ID.eq(id).and(EAFA_SUBMISSION.STATE.`in`(from.map { it.name })))
                .execute() == 1

        fun update(
            id: UUID,
            change: (UpdateSetMoreStep<EafaSubmissionRecord>) -> UpdateSetMoreStep<EafaSubmissionRecord>,
        ) {
            change(update()).where(EAFA_SUBMISSION.ID.eq(id)).execute()
        }

        private fun update(): UpdateSetMoreStep<EafaSubmissionRecord> =
            dsl.update(EAFA_SUBMISSION).set(EAFA_SUBMISSION.UPDATED_AT, clock.instant().utc())
    }

    private companion object {
        const val BASE = "BASE"
    }
}

private fun Json.jsonb(value: Any?): JSONB = JSONB.valueOf(write(value))

private fun EafaSubmissionRecord.toRow(json: Json) =
    EafaRow(
        id = checkNotNull(id),
        filingId = FilingId(checkNotNull(filingId)),
        document = NavDocument.valueOf(checkNotNull(declarationSchema)),
        method = checkNotNull(method),
        navCorrection = navCorrection == true,
        barCode = barCode,
        referenceProcessingId = referenceProcessingId,
        referenceIndex = referenceIndex,
        state = NavSubmissionState.valueOf(checkNotNull(state)),
        stateBeforeSkip = stateBeforeSkip?.let(NavSubmissionState::valueOf),
        navVersion = navVersion,
        uploadId = uploadId,
        processingId = processingId,
        navStatus = navStatus,
        ebevStatus = ebevStatus,
        longRunWarning = longRunWarning,
        readyAt = readyAt?.inUtc(),
        issues = issues?.let { json.read<List<Issue>>(it.data()) }.orEmpty(),
        messages = messages?.let { json.read<List<NavMessage>>(it.data()) }.orEmpty(),
        lineInvoices = lineInvoices?.let { json.read<List<LineInvoice>>(it.data()) }.orEmpty(),
        xmlDocumentId = xmlDocumentId?.let(::DocumentId),
        xmlSha3 = xmlSha3,
        summary = summary?.let { json.read<DeclarationSummaryFigures>(it.data()) },
        navSummary = navSummary?.let { json.read<DeclarationSummaryFigures>(it.data()) },
        commandActor = commandActor,
        commandChannel = commandChannel?.let(NavSubmitChannel::valueOf),
        commandConfirmation = commandConfirmation,
        commandAt = commandAt?.inUtc(),
        submittedAt = submittedAt?.inUtc(),
        bevfeldDocumentId = bevfeldDocumentId?.let(::DocumentId),
        attempts = attempts ?: 0,
        nextAttemptAt = nextAttemptAt?.inUtc(),
        lastError = lastError,
    )
