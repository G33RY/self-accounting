package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.NavDocument
import hu.gergoimre.selfaccounting.app.filing.api.NavMessage
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.ABORTED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.BLOCKED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.EBEV_READY
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.EXPIRED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.GAVE_UP
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.PENDING_AUTHORIZATION
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.PREPARING
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.PROCESSING
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.READY
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.SUBMITTED
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionState.SUBMIT_UNCONFIRMED
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.existing
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.nav.common.NavApiException
import hu.gergoimre.selfaccounting.nav.common.NavTransportException
import hu.gergoimre.selfaccounting.nav.eafa.EafaPreparationClient
import hu.gergoimre.selfaccounting.nav.eafa.ProcessingStatus
import hu.gergoimre.selfaccounting.nav.eafa.UploadDocument
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The automatic half of NAV submission (docs/eafa-m2m.md): each due `eafa_submission` row is moved one
 * step with read-only or preparing calls only — upload, finalize and status queries, which file
 * nothing. It holds only an [EafaPreparationClient], which has no submit operation, so nothing here
 * can file a return; that takes the owner's command ([EafaSubmitCommands]).
 *
 * A row is prepared once, right after approval; it is never uploaded again on its own (an expired,
 * failed or given-up one waits for the owner's "Check with NAV again"). NAV that is busy or out of
 * reach is retried with backoff and then given up with an alert.
 */
@Component
class EafaPreparation(
    private val access: EafaPreparationAccess,
    private val repo: EafaSubmissionRepository,
    private val drafts: EafaDrafts,
    private val filed: EafaFiled,
    private val filings: FilingRepository,
    private val retries: EafaRetryRepository,
    private val notices: EafaNotices,
    private val audit: AuditLog,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Moves every due row one step; the number of rows looked at. */
    fun sweep(): Int {
        val client = access.client ?: return 0
        val now = clock.instant()
        val due = retries.claimDue(now, now.plus(LEASE), BATCH)
        due.forEach { step(client, repo.get(it)) }
        return due.size
    }

    private fun step(
        client: EafaPreparationClient,
        row: EafaRow,
    ) {
        val filing = filings.existing(row.filingId)
        // A version replaced or filed by hand before NAV had it is left alone.
        if (!row.state.filedOrFiling && filing.state != FilingState.APPROVED) {
            repo.nextLook(row.id, null)
            return
        }
        try {
            when (row.state) {
                PREPARING -> prepare(client, filing, row)
                PROCESSING -> poll(client, filing, row)
                READY -> watchExpiry(filing, row)
                SUBMIT_UNCONFIRMED -> settle(client, filing, row)
                SUBMITTED, PENDING_AUTHORIZATION -> followEbev(client, filing, row)
                else -> repo.nextLook(row.id, null)
            }
        } catch (e: NavApiException) {
            navRefused(filing, row, e)
        } catch (e: NavTransportException) {
            failed(filing, row, e.message)
        }
    }

    private fun prepare(
        client: EafaPreparationClient,
        filing: Filing,
        row: EafaRow,
    ) {
        if (row.document == NavDocument.A60 && !vatUploaded(filing, row)) return
        val frequency = drafts.frequency(filing) ?: return block(filing, row, listOf(issue("EAFA_FREQUENCY_UNKNOWN", blocking = true)))
        val query = drafts.versionQuery(filing, row, frequency)
        val highest = client.highestVersion(query)
        // A finalize whose answer was lost: NAV holds our version already, so it is not uploaded again.
        if (row.uploadId != null && row.navVersion != null && highest?.version == row.navVersion) {
            processing(row, highest.processingId)
            return
        }
        val version = (highest?.version ?: 0) + 1
        val upload =
            when (val built = drafts.build(filing, row, frequency, version, LocalDate.now(clock))) {
                is EafaUpload.Blocked -> return block(filing, row, built.issues)
                is EafaUpload.Ready -> built
            }
        val xmlDocument = filed.store(upload.xml, "${row.document.name.lowercase()}-${filing.periodStart}-v$version.xml")
        val receipt = client.upload(UploadDocument(EafaDrafts.schema(row.document), filing.periodStart, filing.periodEnd, upload.xml))
        repo.uploaded(row.id, Upload(version, receipt.uploadId, xmlDocument, receipt.contentHash, upload.summary, upload.lineInvoices))
        processing(row, client.finalize(receipt.uploadId))
        audit.record(
            Actor.SYSTEM,
            AuditAction.EAFA_PREPARED,
            "filing",
            filing.id,
            mapOf("document" to row.document, "version" to version, "xmlSha3" to receipt.contentHash),
        )
    }

    /** NAV keeps one upload at a time (spec p. 143): the A60 waits until the VAT return has its processing ID. */
    private fun vatUploaded(
        filing: Filing,
        row: EafaRow,
    ): Boolean {
        val vat = repo.forFiling(filing.id).firstOrNull { it.document == NavDocument.VAT_DECLARATION } ?: return true
        if (vat.processingId != null) return true
        if (vat.state == PREPARING) {
            repo.nextLook(row.id, clock.instant().plus(WAIT_FOR_VAT))
        } else {
            block(filing, row, listOf(issue("EAFA_VAT_NOT_PREPARED", blocking = true)))
        }
        return false
    }

    private fun processing(
        row: EafaRow,
        processingId: String,
    ) {
        repo.processing(row.id, processingId)
    }

    private fun block(
        filing: Filing,
        row: EafaRow,
        issues: List<Issue>,
    ) {
        if (repo.blocked(row.id, issues)) {
            notices.raise(filing, row, "EAFA_BLOCKED", Severity.WARNING, issues.take(MAX_LISTED).map { it.asText() })
        }
    }

    private fun poll(
        client: EafaPreparationClient,
        filing: Filing,
        row: EafaRow,
    ) {
        val status = client.processingStatus(checkNotNull(row.processingId), EafaDrafts.schema(row.document))
        val messages = messages(row, status)
        repo.checked(row.id, status.state, status.longRunWarning, messages)
        when (status.state) {
            NAV_FINISHED -> ready(filing, row)
            NAV_ABORTED -> aborted(filing, row, messages, setOf(PROCESSING))
            NAV_SUBMITTED -> filed.record(row, null, client.bevfeld(checkNotNull(row.processingId), EafaDrafts.schema(row.document)))
            else -> repo.nextLook(row.id, clock.instant().plus(POLL))
        }
    }

    private fun ready(
        filing: Filing,
        row: EafaRow,
    ) {
        val now = clock.instant()
        if (!repo.ready(row.id, now)) return
        repo.nextLook(row.id, now.plus(EXPIRY).minus(EXPIRY_WARNING))
        val rows = repo.forFiling(filing.id)
        if (rows.all { it.state == READY }) notices.ready(filing, rows)
    }

    private fun aborted(
        filing: Filing,
        row: EafaRow,
        messages: List<NavMessage>,
        from: Set<NavSubmissionState>,
    ) {
        if (!repo.transition(row.id, from, ABORTED)) return
        repo.nextLook(row.id, null)
        val errors = messages.filter { it.level == ERROR }
        audit.record(
            Actor.SYSTEM,
            AuditAction.EAFA_CHECK_FAILED,
            "filing",
            filing.id,
            mapOf("document" to row.document, "processingId" to row.processingId, "errors" to errors.size),
        )
        notices.raise(
            filing,
            row,
            "EAFA_ABORTED",
            Severity.CRITICAL,
            errors.take(MAX_LISTED).map {
                Catalog.text("alert.EAFA_ABORTED.message", "invoice" to (it.invoiceNumber ?: "–"), "code" to it.code, "text" to it.text)
            },
        )
    }

    /** NAV drops a checked, unsubmitted return 30 days after its check (spec p. 153): warned 5 days before, then EXPIRED. */
    private fun watchExpiry(
        filing: Filing,
        row: EafaRow,
    ) {
        val now = clock.instant()
        val expiresAt = checkNotNull(row.readyAt).toInstant().plus(EXPIRY)
        when {
            !now.isBefore(expiresAt) -> {
                if (repo.transition(row.id, setOf(READY), EXPIRED)) notices.raise(filing, row, "EAFA_EXPIRED", Severity.WARNING)
                repo.nextLook(row.id, null)
            }

            !now.isBefore(expiresAt.minus(EXPIRY_WARNING)) -> {
                notices.raise(
                    filing,
                    row,
                    "EAFA_EXPIRING",
                    Severity.WARNING,
                    emptyList(),
                    "expiresAt" to expiresAt.atOffset(ZoneOffset.UTC).toLocalDate(),
                )
                repo.nextLook(row.id, expiresAt)
            }

            else -> {
                repo.nextLook(row.id, expiresAt.minus(EXPIRY_WARNING))
            }
        }
    }

    /**
     * A submit NAV did not answer: the status says whether it went through. Still FINISHED after a
     * while: it did not, the row is READY again and the owner is told to press Submit again. It is
     * never submitted again from here.
     */
    private fun settle(
        client: EafaPreparationClient,
        filing: Filing,
        row: EafaRow,
    ) {
        val schema = EafaDrafts.schema(row.document)
        val status = client.processingStatus(checkNotNull(row.processingId), schema)
        repo.checked(row.id, status.state, status.longRunWarning, messages = null)
        val commandedAt = checkNotNull(row.commandAt).toInstant()
        when {
            status.state == NAV_SUBMITTED -> {
                filed.record(row, null, client.bevfeld(checkNotNull(row.processingId), schema))
            }

            status.state == NAV_ABORTED -> {
                aborted(filing, row, messages(row, status), setOf(SUBMIT_UNCONFIRMED))
            }

            status.state == NAV_FINISHED && !clock.instant().isBefore(commandedAt.plus(SETTLE_AFTER)) -> {
                if (repo.transition(row.id, setOf(SUBMIT_UNCONFIRMED), READY)) {
                    notices.raise(filing, row, "EAFA_NOT_CONFIRMED", Severity.WARNING)
                }
                watchExpiry(filing, repo.get(row.id))
            }

            else -> {
                repo.nextLook(row.id, clock.instant().plus(POLL))
            }
        }
    }

    /** After filing, eBEV may need the primary user's approval (spec pp. 184–185); followed for [EBEV_FOLLOW]. */
    private fun followEbev(
        client: EafaPreparationClient,
        filing: Filing,
        row: EafaRow,
    ) {
        val schema = EafaDrafts.schema(row.document)
        if (row.bevfeldDocumentId == null) client.bevfeld(checkNotNull(row.processingId), schema)?.let { filed.attachReceipt(row, it) }
        val status = client.processingStatus(checkNotNull(row.processingId), schema)
        repo.ebevStatus(row.id, status.ebev)
        val now = clock.instant()
        when (status.ebev) {
            EBEV_DONE -> {
                repo.transition(row.id, setOf(SUBMITTED, PENDING_AUTHORIZATION), EBEV_READY)
                repo.nextLook(row.id, null)
                return
            }

            EBEV_PENDING_AUTHORIZATION -> {
                if (repo.transition(row.id, setOf(SUBMITTED), PENDING_AUTHORIZATION)) {
                    notices.raise(filing, row, "EAFA_PENDING_AUTHORIZATION", Severity.CRITICAL)
                }
            }
        }
        val submittedAt = checkNotNull(row.submittedAt).toInstant()
        repo.nextLook(row.id, if (now.isBefore(submittedAt.plus(EBEV_FOLLOW))) now.plus(EBEV_POLL) else null)
    }

    private fun messages(
        row: EafaRow,
        status: ProcessingStatus,
    ): List<NavMessage> =
        status.messages.map { m ->
            val line = m.pointer?.line
            val invoice = line?.let { row.lineInvoices.getOrNull(it - 1) }
            NavMessage(m.resultCode, m.errorCode, m.message, line, invoice?.invoiceId, invoice?.number)
        }

    /**
     * NAV answered with an error. Busy (429, 503 and other 5xx) is retried; a refused technical user
     * gives up at once and names the missing VM2M right; anything else is given up with NAV's words.
     */
    private fun navRefused(
        filing: Filing,
        row: EafaRow,
        e: NavApiException,
    ) {
        when {
            e.httpStatus == HTTP_TOO_MANY || e.httpStatus >= HTTP_SERVER_ERROR || e.errorCode in BUSY -> {
                failed(filing, row, e.message)
            }

            e.errorCode in FORBIDDEN -> {
                giveUp(filing, row, e.message, "EAFA_FORBIDDEN", "errorCode" to e.errorCode)
            }

            else -> {
                giveUp(filing, row, e.message, "EAFA_NAV_ERROR", "errorCode" to (e.errorCode ?: e.httpStatus))
            }
        }
    }

    private fun failed(
        filing: Filing,
        row: EafaRow,
        error: String?,
    ) {
        log.warn("eÁFA {} of filing {} ({}) failed: {}", row.document, filing.id, row.state, error)
        val decision = retries.failed(row.id, error, clock.instant())
        if (decision == RetryDecision.GiveUp) giveUp(filing, row, error, "EAFA_GAVE_UP")
    }

    /** Stops looking at [row]: one not yet filed becomes GAVE_UP; one NAV may have filed keeps its state, for a later check. */
    private fun giveUp(
        filing: Filing,
        row: EafaRow,
        error: String?,
        code: String,
        vararg params: Pair<String, Any?>,
    ) {
        retries.abandoned(row.id, error, clock.instant())
        if (!row.state.filedOrFiling) repo.transition(row.id, setOf(row.state), GAVE_UP)
        notices.raise(filing, row, code, Severity.CRITICAL, emptyList(), *params)
    }

    companion object {
        private val LEASE = Duration.ofMinutes(3)
        private const val BATCH = 10
        private val POLL = Duration.ofMinutes(1)
        private val WAIT_FOR_VAT = Duration.ofMinutes(1)
        val EXPIRY: Duration = Duration.ofDays(30)
        val EXPIRY_WARNING: Duration = Duration.ofDays(5)

        /** How long an unanswered submit is given before a still-FINISHED status counts as not filed. */
        private val SETTLE_AFTER = Duration.ofMinutes(10)
        private val EBEV_POLL = Duration.ofMinutes(30)
        private val EBEV_FOLLOW = Duration.ofDays(7)
        private const val MAX_LISTED = 10
        private const val ERROR = "ERROR"
        private const val NAV_FINISHED = "FINISHED"
        private const val NAV_ABORTED = "ABORTED"
        private const val NAV_SUBMITTED = "SUBMITTED"
        private const val EBEV_DONE = "EBEV_READY"
        private const val EBEV_PENDING_AUTHORIZATION = "PENDING_AUTHORIZATION"
        private const val HTTP_TOO_MANY = 429
        private const val HTTP_SERVER_ERROR = 500
        private val BUSY = setOf("TOO_MANY_REQUESTS", "SERVICE_UNAVAILABLE")
        private val FORBIDDEN = setOf("FORBIDDEN", "FILING_ROLE_FORBIDDEN", "QUERY_ROLE_FORBIDDEN", "INVALID_SECURITY_USER")

        /** When a READY row expires at NAV. */
        fun expiresAt(readyAt: Instant): Instant = readyAt.plus(EXPIRY)
    }
}
