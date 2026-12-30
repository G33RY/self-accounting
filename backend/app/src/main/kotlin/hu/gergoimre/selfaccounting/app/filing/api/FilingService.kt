package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.DocumentStatus
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.filing.internal.CarryForwardUnknown
import hu.gergoimre.selfaccounting.app.filing.internal.FilingApprovals
import hu.gergoimre.selfaccounting.app.filing.internal.FilingCalculator
import hu.gergoimre.selfaccounting.app.filing.internal.FilingPeriod
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRefresher
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.FilingSubmissions
import hu.gergoimre.selfaccounting.app.filing.internal.TelegramConfirmationRepository
import hu.gergoimre.selfaccounting.app.filing.internal.existing
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.AccountantFiguresRepository
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.Language
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.revision.SelfRevision
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.core.JacksonException
import java.math.BigDecimal
import java.security.SecureRandom
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.HexFormat
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A refresh made a new version: a recomputation, or a revision of an approved or submitted one (with its alert). */
data class FilingChange(
    val filingId: FilingId,
    val kind: FilingKind,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val version: Int,
    val selfRevision: Boolean,
    val alertId: AlertId?,
    /** [Filing.formCode] of the new version. */
    val form: String?,
)

data class RefreshSummary(
    val computed: Int,
    val created: Int,
    val selfRevisions: Int,
    val note: Text?,
    val changes: List<FilingChange> = emptyList(),
)

/** How a filing resting on provisional inputs was confirmed, recorded in the audit log. */
enum class ConfirmationPath { NONE, TYPED, TELEGRAM_SECOND_BUTTON }

/** A Telegram approval: done, or waiting for the second button of a provisional filing. */
sealed interface TelegramApproval {
    data class Approved(
        val filing: Filing,
    ) : TelegramApproval

    data class NeedsConfirmation(
        val filing: Filing,
        val token: String,
        val expiresAt: OffsetDateTime,
    ) : TelegramApproval
}

/**
 * Filing versions and their state machine:
 * DRAFT/BLOCKED/AWAITING_APPROVAL → APPROVED → SUBMITTED → ACCEPTED | REJECTED, and SUPERSEDED for a
 * version replaced because its inputs changed. A submitted filing is never overwritten: a different
 * recomputation becomes a new version that revises it (önellenőrzés), with an alert and a question.
 */
@Service
class FilingService(
    private val repo: FilingRepository,
    private val refresher: FilingRefresher,
    private val bankTransactions: BankTransactionService,
    private val approvals: FilingApprovals,
    private val submissions: FilingSubmissions,
    private val alerts: AlertService,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    fun get(id: FilingId): Filing = repo.existing(id)

    fun list(
        kind: FilingKind?,
        includeSuperseded: Boolean,
    ): List<Filing> = repo.list(kind, includeSuperseded)

    fun versions(id: FilingId): List<Filing> = get(id).let { repo.versions(it.kind, it.periodStart) }

    /**
     * Recomputes every finished period; idempotent (unchanged inputs create nothing). [causes] say
     * what changed (e.g. a corrected invoice) and are listed on a self-revision alert. A period before
     * [ManagedFrom] is stored as [FilingState.EXTERNAL]; until that is set nothing is prepared.
     * A refresh follows changed invoices, so it first records which bank rows pay the purchases.
     */
    fun refreshAll(cause: Text): RefreshSummary = refreshAll(listOf(cause))

    fun refreshAll(causes: List<Text> = emptyList()): RefreshSummary {
        bankTransactions.linkInvoicePayments()
        return refresher.refreshAll(causes)
    }

    /**
     * Approves the current version. A filing that relies on provisional rule values needs the exact
     * confirmation phrase (`filing.provisionalConfirmation`, in English or Hungarian), so it can never
     * be approved by one click. This is the internal path; the web uses the [IfMatch] overload.
     */
    fun approve(
        id: FilingId,
        via: String,
        actor: String,
        confirmation: String?,
    ): Filing = approvals.approve(get(id), via, actor, confirmation, expectedRowVersion = null)

    /** [approve] from the web, only while the filing is still at the version the page showed. */
    fun approve(
        id: FilingId,
        via: String,
        actor: String,
        confirmation: String?,
        ifMatch: IfMatch,
    ): Filing = conditionally(id, ifMatch) { approvals.approve(it, via, actor, confirmation, it.rowVersion) }

    /**
     * The "Jóváhagyom" button. A filing without provisional inputs is approved; one with provisional
     * inputs is not, and gets a second button that alone confirms it, valid for [CONFIRMATION_TTL].
     */
    fun approveFromTelegram(
        id: FilingId,
        actor: String,
    ): TelegramApproval = approvals.approveFromTelegram(get(id), actor)

    /** The second Telegram button: approves only with an unused, unexpired token issued for this filing. */
    fun confirmProvisionalFromTelegram(
        id: FilingId,
        token: String,
        actor: String,
    ): Filing = approvals.confirmProvisionalFromTelegram(id, token, actor)

    /**
     * Records a return the owner submitted by hand: NAV's érkeztetési szám (required; its format is
     * not published, so it is kept as typed) and, optionally, the receipt PDF as a stored document.
     * This is the internal path; the web uses the [IfMatch] overload.
     */
    fun markSubmitted(
        id: FilingId,
        submissionRef: String?,
        actor: String,
        receipt: IncomingFile? = null,
    ): Filing = submissions.markSubmitted(get(id), submissionRef, actor, receipt, expectedRowVersion = null)

    /** [markSubmitted] from the web, only while the filing is still at the version the page showed. */
    fun markSubmitted(
        id: FilingId,
        submissionRef: String?,
        actor: String,
        receipt: IncomingFile?,
        ifMatch: IfMatch,
    ): Filing = conditionally(id, ifMatch) { submissions.markSubmitted(it, submissionRef, actor, receipt, it.rowVersion) }

    /** NAV's answer to a submitted return, entered on the web while the filing is at the version the page showed. */
    fun markAccepted(
        id: FilingId,
        accepted: Boolean,
        actor: String,
        ifMatch: IfMatch,
    ): Filing =
        conditionally(id, ifMatch) { filing ->
            if (filing.state != FilingState.SUBMITTED) {
                throw FilingError.NOT_SUBMITTED.exception(filing.labelParams("state" to filing.state))
            }
            val target = if (accepted) FilingState.ACCEPTED else FilingState.REJECTED
            if (!repo.transition(id, setOf(FilingState.SUBMITTED), target, filing.rowVersion)) IfMatch.lostRace(filing.rowVersion)
            audit.record(actor, if (accepted) AuditAction.FILING_ACCEPTED else AuditAction.FILING_REJECTED, "filing", id)
            if (!accepted) {
                alerts.raise(
                    "FILING_REJECTED",
                    Severity.CRITICAL,
                    Catalog.text("alert.FILING_REJECTED", filing.labelParams()),
                    "filing-rejected:$id",
                    "filing",
                    id,
                )
            }
            get(id)
        }

    /** Marks a return paid by hand on the web, while it is at the version the page showed; bank matching is [FilingPaymentService]. */
    fun markPaid(
        id: FilingId,
        amount: Money?,
        actor: String,
        ifMatch: IfMatch,
    ): Filing = conditionally(id, ifMatch) { read -> submissions.markPaid(payable(read), amount, actor) }

    /** Only a return that is approved or further along can be paid. */
    private fun payable(filing: Filing): Filing {
        if (filing.state !in setOf(FilingState.APPROVED, FilingState.SUBMITTED, FilingState.ACCEPTED)) {
            throw FilingError.NOT_PAYABLE.exception(filing.labelParams("state" to filing.state))
        }
        return filing
    }

    /**
     * A web write (D6): in one transaction, the filing is read (404 first), its `If-Match` checked
     * against the row version, and [write] runs with the filing as read, before any state check.
     */
    private fun conditionally(
        id: FilingId,
        ifMatch: IfMatch,
        write: (Filing) -> Filing,
    ): Filing =
        inTransaction {
            val filing = get(id)
            ifMatch.check(filing.rowVersion)
            write(filing)
        }

    private fun <T : Any> inTransaction(work: () -> T): T = checkNotNull(tx.execute { work() }) { "the transaction returned nothing" }

    companion object {
        /** The typed phrase that approves a filing on provisional inputs, in any of the languages. */
        fun isProvisionalConfirmation(typed: String?): Boolean =
            Language.entries.any {
                typed?.trim()?.uppercase(it.locale) == Catalog.render("filing.provisionalConfirmation", emptyMap(), it).uppercase(it.locale)
            }

        val CONFIRMATION_TTL: Duration = Duration.ofMinutes(10)
    }
}
