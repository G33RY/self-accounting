package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.filing.api.A60LineSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.NavDocument
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionDocument
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.ABORTED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.BLOCKED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.EBEV_READY
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.EXPIRED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.GAVE_UP
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.PENDING_AUTHORIZATION
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.PREPARING
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.READY
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.SKIPPED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.SUBMITTED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.SUBMIT_UNCONFIRMED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionView
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.existing
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * NAV submission of a filing version, except the submit itself ([EafaSubmitCommands]): which versions
 * are offered and as what (base return, self-check, A60 correction), opening them on approval, the
 * owner's skip, undo and "Check with NAV again", a NAV-requested correction, and the page's view.
 */
@Component
class EafaSubmissions(
    private val repo: EafaSubmissionRepository,
    private val drafts: EafaDrafts,
    private val filings: FilingRepository,
    private val managedFrom: ManagedFrom,
    private val jobs: JobRequests,
    private val audit: AuditLog,
    private val props: AppProperties,
    private val clock: Clock,
) {
    /** What [filing] would go to NAV as, or why it cannot. */
    sealed interface Offer {
        data class Open(
            val openings: List<EafaOpening>,
        ) : Offer

        data class NotOffered(
            val reason: String,
        ) : Offer
    }

    fun offer(filing: Filing): Offer {
        val vat = drafts.vatOf(filing)
        return when {
            !props.nav.eafaConfigured -> Offer.NotOffered("disabled")
            filing.kind != FilingKind.VAT_RETURN -> Offer.NotOffered("kind")
            managedFrom.isExternal(filing.periodEnd) != false -> Offer.NotOffered("external")
            vat == null || !filing.required -> Offer.NotOffered("notRequired")
            else -> filing.revisesFilingId?.let { revision(filings.existing(it), vat.a60) } ?: base(vat.a60.isNotEmpty())
        }
    }

    private fun base(withA60: Boolean): Offer =
        Offer.Open(
            listOfNotNull(
                EafaOpening(NavDocument.VAT_DECLARATION, EafaDrafts.BASE, null, null),
                EafaOpening(NavDocument.A60, EafaDrafts.BASE, null, null).takeIf { withA60 },
            ),
        )

    /**
     * A new version of a return NAV has: a self-check of the one the app submitted, and of the A60 a
     * correction when its partner lines changed. A return filed by hand cannot be modified over M2M
     * (spec pp. 33–34).
     */
    private fun revision(
        earlier: Filing,
        a60: List<A60LineSnapshot>,
    ): Offer {
        val earlierRows = repo.forFiling(earlier.id)
        val earlierVat = earlierRows.firstOrNull { it.document == NavDocument.VAT_DECLARATION }?.takeIf { it.state in FILED }
        earlierVat ?: return Offer.NotOffered("revisesManual")
        val vatOpening =
            EafaOpening(
                NavDocument.VAT_DECLARATION,
                EafaDrafts.SELF_CHECK,
                earlierVat.processingId,
                nextIndex(earlierVat, EafaDrafts.SELF_CHECK),
            )
        val earlierA60Lines = drafts.vatOf(earlier)?.a60.orEmpty()
        val earlierA60 = earlierRows.firstOrNull { it.document == NavDocument.A60 }
        val a60Opening =
            when {
                !EafaStatementBuilder.a60Changed(earlierA60Lines, a60) -> {
                    null
                }

                earlierA60 != null && earlierA60.state in FILED -> {
                    EafaOpening(
                        NavDocument.A60,
                        EafaDrafts.CORRECTION,
                        earlierA60.processingId,
                        nextIndex(earlierA60, EafaDrafts.CORRECTION),
                    )
                }

                earlierA60Lines.isEmpty() -> {
                    EafaOpening(NavDocument.A60, EafaDrafts.BASE, null, null)
                }

                else -> {
                    return Offer.NotOffered("revisesManual")
                }
            }
        return Offer.Open(listOfNotNull(vatOpening, a60Opening))
    }

    private fun nextIndex(
        earlier: EafaRow,
        method: String,
    ): Int = (if (earlier.method == method) checkNotNull(earlier.referenceIndex) else 0) + 1

    /** Right after approval (the owner's decision Q1): the rows are opened and prepared once, at the next tick. */
    fun opened(filing: Filing) {
        val offer = offer(filing) as? Offer.Open ?: return
        repo.open(filing.id, offer.openings)
        jobs.request(EafaJobs.PREPARE, Catalog.text("filing.cause.eafaApproved", filing.labelParams()))
    }

    /** "Don't submit through the app": every document not yet with NAV for filing stops; the filing stays APPROVED. */
    fun skip(
        filing: Filing,
        actor: String,
    ) {
        approved(filing)
        val skipped = repo.forFiling(filing.id).filter { !it.state.filedOrFiling && it.state != SKIPPED }.filter { stop(it) }
        if (skipped.isEmpty()) throw FilingError.NAV_NOTHING_TO_SKIP.exception(filing.labelParams())
        audit.record(actor, AuditAction.EAFA_SKIPPED, "filing", filing.id, mapOf("documents" to skipped.map { it.document }))
    }

    /** "Use NAV submission again": each skipped document returns to where it was, and is looked at again if it was on its way. */
    fun undoSkip(
        filing: Filing,
        actor: String,
    ) {
        approved(filing)
        val undone =
            repo.forFiling(filing.id).filter { it.state == SKIPPED }.filter { row ->
                val back = row.stateBeforeSkip ?: PREPARING
                repo.unskip(row.id, back, clock.instant().takeIf { back in MOVING })
            }
        if (undone.isEmpty()) throw FilingError.NAV_NOT_SKIPPED.exception(filing.labelParams())
        jobs.request(EafaJobs.PREPARE)
        audit.record(actor, AuditAction.EAFA_SKIP_UNDONE, "filing", filing.id, mapOf("documents" to undone.map { it.document }))
    }

    /**
     * "Check with NAV again": a document stopped before filing (blocked, failed, expired, given up) is
     * prepared afresh at a new version; one NAV may have filed is only asked about again. A version
     * approved while NAV submission was off is opened now.
     */
    fun recheck(
        filing: Filing,
        actor: String,
    ) {
        val rows = repo.forFiling(filing.id)
        if (rows.isEmpty()) {
            approved(filing)
            when (val offer = offer(filing)) {
                is Offer.NotOffered -> throw FilingError.NAV_NOT_OFFERED.exception(
                    filing.labelParams("reason" to notOfferedText(offer.reason)),
                )

                is Offer.Open -> opened(filing)
            }
            return
        }
        val restarted = rows.filter { it.state in RESTARTABLE && filing.state == FilingState.APPROVED }.filter(::restart)
        val asked = rows.filter { it.state in ASKABLE && it.nextAttemptAt == null }.onEach { repo.nextLook(it.id, clock.instant()) }
        if (restarted.isEmpty() && asked.isEmpty()) throw FilingError.NAV_NOTHING_TO_RECHECK.exception(filing.labelParams())
        jobs.request(EafaJobs.PREPARE)
        audit.record(actor, AuditAction.EAFA_RECHECKED, "filing", filing.id, mapOf("documents" to (restarted + asked).map { it.document }))
    }

    /**
     * "NAV asked for this correction" (spec pp. 33–34): the VAT return is prepared again as a base return
     * marked `navCorrection`, referring to the corrected return with NAV's [barCode]. Only a base return
     * the app submitted can be corrected so; anything else is filed by hand.
     */
    fun navCorrection(
        filing: Filing,
        barCode: String,
        actor: String,
    ) {
        approved(filing)
        val code = barCode.trim()
        if (!BAR_CODE.matches(code)) throw FilingError.NAV_BAR_CODE_INVALID.exception()
        val (row, corrected) = correctionOf(filing) ?: throw FilingError.NAV_CORRECTION_UNSUPPORTED.exception()
        repo.navCorrection(row.id, code, checkNotNull(corrected.processingId))
        restart(repo.get(row.id))
        jobs.request(EafaJobs.PREPARE)
        audit.record(actor, AuditAction.EAFA_RECHECKED, "filing", filing.id, mapOf("navCorrection" to code))
    }

    /** The VAT row of [filing] still to go to NAV, and the base return the app filed that it corrects; null when there is none. */
    private fun correctionOf(filing: Filing): Pair<EafaRow, EafaRow>? {
        val corrected =
            filing.revisesFilingId
                ?.let { repo.forFiling(it) }
                ?.firstOrNull { it.document == NavDocument.VAT_DECLARATION && it.state in FILED && it.method == EafaDrafts.BASE }
        val row = repo.forFiling(filing.id).firstOrNull { it.document == NavDocument.VAT_DECLARATION && !it.state.filedOrFiling }
        return if (corrected != null && row != null) row to corrected else null
    }

    /** The owner filed [filingId] by hand (mark-submitted): nothing of it goes to NAV from the app any more. */
    fun filedByHand(filingId: FilingId) {
        repo.forFiling(filingId).filter { !it.state.filedOrFiling && it.state != SKIPPED }.forEach { stop(it) }
    }

    fun view(filing: Filing): NavSubmissionView {
        val rows = repo.forFiling(filing.id)
        val approved = filing.state == FilingState.APPROVED
        val vat = rows.firstOrNull { it.document == NavDocument.VAT_DECLARATION }
        val a60 = rows.firstOrNull { it.document == NavDocument.A60 }
        val notOffered = notOffered(filing, rows)
        return NavSubmissionView(
            enabled = props.nav.eafaConfigured,
            notOffered = notOffered,
            documents = rows.map(::document),
            canSubmit = approved && vat?.state == READY && (a60 == null || a60.state == READY),
            canSubmitA60Only = vat?.state in FILED && a60?.state == READY,
            canSkip = approved && rows.any { !it.state.filedOrFiling && it.state != SKIPPED },
            canUndoSkip = approved && rows.any { it.state == SKIPPED },
            canRecheck = notOffered == null && canRecheck(rows, approved),
        )
    }

    /** Why the page offers no NAV submission for [filing]; null when it does. */
    private fun notOffered(
        filing: Filing,
        rows: List<EafaRow>,
    ): Text? =
        when {
            !props.nav.eafaConfigured -> notOfferedText("disabled")
            rows.none { it.state.filedOrFiling } && filing.state in HAND_FILED -> notOfferedText("markedSubmitted")
            rows.isEmpty() && filing.state in BEFORE_APPROVAL -> notOfferedText("notApproved")
            rows.isEmpty() -> (offer(filing) as? Offer.NotOffered)?.let { notOfferedText(it.reason) }
            else -> null
        }

    private fun canRecheck(
        rows: List<EafaRow>,
        approved: Boolean,
    ): Boolean {
        val restartable = approved && rows.any { it.state in RESTARTABLE }
        val askable = rows.any { it.state in ASKABLE && it.nextAttemptAt == null }
        return restartable || askable || (approved && rows.isEmpty())
    }

    private fun document(row: EafaRow) =
        NavSubmissionDocument(
            document = row.document,
            state = row.state,
            method = row.method,
            navCorrection = row.navCorrection,
            navVersion = row.navVersion,
            processingId = row.processingId,
            navStatus = row.navStatus,
            ebevStatus = row.ebevStatus,
            longRunWarning = row.longRunWarning,
            readyAt = row.readyAt,
            expiresAt = row.readyAt?.takeIf { row.state == READY }?.plus(EafaPreparation.EXPIRY),
            issues = row.issues,
            messages = row.messages,
            xmlDocumentId = row.xmlDocumentId,
            xmlSha3 = row.xmlSha3,
            lineCount = row.lineInvoices.size,
            summary = row.summary,
            navSummary = row.navSummary,
            commandedBy = row.commandActor,
            commandChannel = row.commandChannel,
            commandedAt = row.commandAt,
            submittedAt = row.submittedAt,
            receiptDocumentId = row.bevfeldDocumentId,
            lastError = row.lastError,
        )

    private fun notOfferedText(reason: String): Text = Catalog.text("filing.nav.notOffered.$reason")

    private fun approved(filing: Filing) {
        if (filing.state != FilingState.APPROVED) throw FilingError.NAV_NOT_APPROVED.exception(filing.labelParams("state" to filing.state))
    }

    private fun stop(row: EafaRow): Boolean = repo.skip(row.id, row.state)

    private fun restart(row: EafaRow): Boolean = repo.restart(row.id, row.state)

    private companion object {
        val FILED = setOf(SUBMITTED, PENDING_AUTHORIZATION, EBEV_READY)
        val RESTARTABLE = setOf(BLOCKED, ABORTED, EXPIRED, GAVE_UP)

        /** States where only NAV's answer is missing: asking again files nothing. */
        val ASKABLE = setOf(SUBMIT_UNCONFIRMED, SUBMITTED, PENDING_AUTHORIZATION)
        val MOVING = setOf(PREPARING, NavSubmissionState.PROCESSING, READY, SUBMIT_UNCONFIRMED)
        val HAND_FILED = setOf(FilingState.SUBMITTED, FilingState.ACCEPTED, FilingState.REJECTED)
        val BEFORE_APPROVAL = setOf(FilingState.DRAFT, FilingState.BLOCKED, FilingState.AWAITING_APPROVAL)
        val BAR_CODE = Regex("[0-9]{10}")
    }
}
