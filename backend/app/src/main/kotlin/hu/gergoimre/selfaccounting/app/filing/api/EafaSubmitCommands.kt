package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.filing.internal.ConfirmationPurpose
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.TelegramConfirmationRepository
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaDrafts
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaFiled
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaNotices
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaRow
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaSubmissionAccess
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaSubmissionRepository
import hu.gergoimre.selfaccounting.app.filing.internal.existing
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavTransportException
import hu.gergoimre.selfaccounting.nav.eafa.SubmitCommand
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.security.SecureRandom
import java.time.Clock
import java.time.OffsetDateTime
import java.util.HexFormat

/**
 * The owner's command to file a checked return with NAV: the only place that builds a [SubmitCommand]
 * and calls `manageDeclarationSubmission` (ArchitectureTest holds this). Each method needs the
 * owner-only `accounting:filing:nav-submit`; the web asks for `"confirm": "SUBMIT"` and the filing's
 * `If-Match`, Telegram for its second, single-use button.
 *
 * Pressing twice files once: the command is recorded and the documents moved READY → SUBMITTING in
 * one transaction before NAV is called, so a second press finds them taken. NAV is called once per
 * document, the VAT return first, then the A60; a call without an answer is SUBMIT_UNCONFIRMED and
 * is settled by status queries, never by calling submit again.
 */
@Component
class EafaSubmitCommands(
    private val access: EafaSubmissionAccess,
    private val repo: EafaSubmissionRepository,
    private val filings: FilingRepository,
    private val filed: EafaFiled,
    private val confirmations: TelegramConfirmationRepository,
    private val notices: EafaNotices,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val random = SecureRandom()

    /** The web's "Submit to NAV": [confirm] must be `SUBMIT` and [ifMatch] the filing's version as the page showed it. */
    @HasAuthority(FilingAuthorities.NAV_SUBMIT)
    fun submitFromWeb(
        id: FilingId,
        confirm: String?,
        ifMatch: IfMatch,
        actor: String,
    ) {
        if (confirm != CONFIRM) throw FilingError.NAV_CONFIRM_REQUIRED.exception()
        val claimed =
            inTransaction {
                val filing = filings.existing(id)
                ifMatch.check(filing.rowVersion)
                claim(filing, actor, NavSubmitChannel.WEB, CONFIRMED_TYPED)
            }
        submit(claimed)
    }

    /** Telegram's first button: files nothing; sends the summary with the second button, valid for 10 minutes. */
    @HasAuthority(FilingAuthorities.NAV_SUBMIT)
    fun offerFromTelegram(
        id: FilingId,
        actor: String,
    ) {
        client()
        val filing = filings.existing(id)
        val rows = submittable(filing)
        val token = HexFormat.of().formatHex(ByteArray(TOKEN_BYTES).also(random::nextBytes))
        val expiresAt = OffsetDateTime.now(clock).plus(FilingService.CONFIRMATION_TTL)
        confirmations.issue(token, id, expiresAt.toInstant(), ConfirmationPurpose.NAV_SUBMIT)
        val form = filing.result["form"]?.toString() ?: filing.kind.name
        notices.confirmSubmit(filing, rows, form, token, expiresAt, "eafa-confirm:$id:$token")
        log.info("NAV submit confirmation offered for filing {} by {}", id, actor)
    }

    /** Telegram's second button: submits only with an unused, unexpired token issued for this filing and this purpose. */
    @HasAuthority(FilingAuthorities.NAV_SUBMIT)
    fun submitFromTelegram(
        id: FilingId,
        token: String,
        actor: String,
    ) {
        client()
        val claimed =
            inTransaction {
                if (!confirmations.use(token, id, ConfirmationPurpose.NAV_SUBMIT)) throw FilingError.NAV_CONFIRMATION_EXPIRED.exception()
                claim(filings.existing(id), actor, NavSubmitChannel.TELEGRAM, CONFIRMED_SECOND_BUTTON)
            }
        submit(claimed)
    }

    /**
     * What one command files: the VAT return and its A60 when NAV checked both, or the A60 alone once
     * the VAT return went through. Anything taken or filed already is "already submitted".
     */
    private fun submittable(filing: Filing): List<EafaRow> {
        val rows = repo.forFiling(filing.id)
        val vat = rows.firstOrNull { it.document == NavDocument.VAT_DECLARATION }
        val a60 = rows.firstOrNull { it.document == NavDocument.A60 }
        val ready =
            when {
                vat == null -> null
                vat.state == NavSubmissionState.READY && (a60 == null || a60.state == NavSubmissionState.READY) -> listOfNotNull(vat, a60)
                vat.state in FILED && a60?.state == NavSubmissionState.READY -> listOf(a60)
                else -> null
            }
        if (ready != null) return ready
        val taken = vat != null && (vat.state.filedOrFiling || a60?.state?.filedOrFiling == true)
        throw (if (taken) FilingError.NAV_ALREADY_SUBMITTED else FilingError.NAV_NOT_READY).exception(filing.labelParams())
    }

    private fun claim(
        filing: Filing,
        actor: String,
        channel: NavSubmitChannel,
        confirmation: String,
    ): List<EafaRow> {
        client()
        val rows = submittable(filing)
        // The VAT return goes only from an approved version; a lone A60 follows a filing NAV already has.
        if (filing.state != FilingState.APPROVED && rows.any { it.document == NavDocument.VAT_DECLARATION }) {
            throw FilingError.NAV_NOT_APPROVED.exception(filing.labelParams("state" to filing.state))
        }
        for (row in rows) {
            if (!repo.claimForSubmit(
                    row.id,
                    actor,
                    channel,
                    confirmation,
                )
            ) {
                throw FilingError.NAV_ALREADY_SUBMITTED.exception(filing.labelParams())
            }
            audit.record(
                actor,
                AuditAction.EAFA_SUBMIT_COMMANDED,
                "filing",
                filing.id,
                mapOf("document" to row.document, "channel" to channel, "confirmation" to confirmation, "xmlSha3" to row.xmlSha3),
            )
        }
        return rows.map { repo.get(it.id) }
    }

    /** Calls NAV once per claimed document, in order; the first one without a filing stops the rest, which return to READY. */
    private fun submit(rows: List<EafaRow>) {
        val client = client()
        rows.forEachIndexed { index, row ->
            val command = SubmitCommand(checkNotNull(row.processingId), EafaDrafts.schema(row.document))
            try {
                val receipt = client.submit(command)
                filed.record(row, receipt.summary, receipt.bevfeld)
            } catch (e: NavTransportException) {
                unconfirmed(row, e.message)
                release(rows.drop(index + 1))
                return
            } catch (e: NavApiException) {
                refused(row, e)
                release(rows.drop(index + 1))
                throw FilingError.NAV_SUBMIT_REFUSED.exception("reason" to (e.navMessage ?: e.errorCode ?: e.httpStatus), cause = e)
            }
        }
    }

    /** No answer: NAV may have filed it. The status sweep finds out; nothing is submitted again. */
    private fun unconfirmed(
        row: EafaRow,
        error: String?,
    ) {
        log.warn("eÁFA submit of {} for filing {} got no answer: {}", row.document, row.filingId, error)
        repo.transition(row.id, setOf(NavSubmissionState.SUBMITTING), NavSubmissionState.SUBMIT_UNCONFIRMED)
        repo.nextLook(row.id, clock.instant())
        audit.record(
            row.commandActor ?: Actor.SYSTEM,
            AuditAction.EAFA_SUBMIT_UNCONFIRMED,
            "filing",
            row.filingId,
            mapOf("document" to row.document, "processingId" to row.processingId, "error" to error),
        )
        notices.raise(filings.existing(row.filingId), row, "EAFA_SUBMIT_UNCONFIRMED", Severity.WARNING)
    }

    /** NAV answered no: the document is not filed and is READY again for the owner to decide. */
    private fun refused(
        row: EafaRow,
        e: NavApiException,
    ) {
        log.warn("eÁFA submit of {} for filing {} refused: {}", row.document, row.filingId, e.message)
        repo.transition(row.id, setOf(NavSubmissionState.SUBMITTING), NavSubmissionState.READY)
        repo.lastError(row.id, e.message)
        notices.raise(
            filings.existing(row.filingId),
            row,
            "EAFA_SUBMIT_REFUSED",
            Severity.CRITICAL,
            emptyList(),
            "reason" to (e.navMessage ?: e.errorCode ?: e.httpStatus),
        )
    }

    private fun release(rows: List<EafaRow>) {
        rows.forEach { repo.transition(it.id, setOf(NavSubmissionState.SUBMITTING), NavSubmissionState.READY) }
    }

    private fun client() = access.client ?: throw FilingError.NAV_SUBMISSION_OFF.exception()

    private fun <T : Any> inTransaction(work: () -> T): T = checkNotNull(tx.execute { work() }) { "the transaction returned nothing" }

    companion object {
        /** The web's explicit confirmation in the request body. */
        const val CONFIRM = "SUBMIT"
        private const val CONFIRMED_TYPED = "WEB_CONFIRM_SUBMIT"
        private const val CONFIRMED_SECOND_BUTTON = "TELEGRAM_SECOND_BUTTON"
        private const val TOKEN_BYTES = 8
        private val FILED = setOf(NavSubmissionState.SUBMITTED, NavSubmissionState.PENDING_AUTHORIZATION, NavSubmissionState.EBEV_READY)
    }
}
