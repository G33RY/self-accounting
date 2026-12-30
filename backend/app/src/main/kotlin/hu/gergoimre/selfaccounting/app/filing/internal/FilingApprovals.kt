package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.filing.api.ConfirmationPath
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.TelegramApproval
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaSubmissions
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.core.rules.ProvisionalInputs
import org.springframework.stereotype.Component
import java.security.SecureRandom
import java.time.Clock
import java.time.OffsetDateTime
import java.util.HexFormat

/**
 * Approving a filing that awaits approval (FilingService.approve and the Telegram buttons). One that
 * relies on provisional rule values needs the typed confirmation phrase or the second Telegram button.
 */
@Component
class FilingApprovals(
    private val repo: FilingRepository,
    private val confirmations: TelegramConfirmationRepository,
    private val navSubmissions: EafaSubmissions,
    private val audit: AuditLog,
    private val clock: Clock,
) {
    private val random = SecureRandom()

    fun approve(
        filing: Filing,
        via: String,
        actor: String,
        confirmation: String?,
        expectedRowVersion: Int?,
    ): Filing {
        awaitingApproval(filing)
        val path =
            if (filing.provisionalInputs.isEmpty()) {
                ConfirmationPath.NONE
            } else {
                if (!FilingService.isProvisionalConfirmation(confirmation)) {
                    throw FilingError.PROVISIONAL_CONFIRMATION_REQUIRED.exception(
                        "filing" to filing.id,
                        "inputs" to filing.provisionalInputs.map(ProvisionalInputs::label),
                        "confirmation" to "provisionalConfirmation",
                    )
                }
                ConfirmationPath.TYPED
            }
        return doApprove(filing, via, actor, path, expectedRowVersion)
    }

    fun approveFromTelegram(
        filing: Filing,
        actor: String,
    ): TelegramApproval {
        awaitingApproval(filing)
        if (filing.provisionalInputs.isEmpty()) {
            return TelegramApproval.Approved(
                doApprove(filing, "TELEGRAM", actor, ConfirmationPath.NONE, expectedRowVersion = null),
            )
        }
        val token = HexFormat.of().formatHex(ByteArray(TOKEN_BYTES).also(random::nextBytes))
        val expiresAt = OffsetDateTime.now(clock).plus(FilingService.CONFIRMATION_TTL)
        confirmations.issue(token, filing.id, expiresAt.toInstant(), ConfirmationPurpose.APPROVE_PROVISIONAL)
        audit.record(
            actor,
            AuditAction.FILING_APPROVAL_CONFIRMATION_REQUESTED,
            "filing",
            filing.id,
            mapOf("expiresAt" to expiresAt.toString()),
        )
        return TelegramApproval.NeedsConfirmation(filing, token, expiresAt)
    }

    fun confirmProvisionalFromTelegram(
        id: FilingId,
        token: String,
        actor: String,
    ): Filing {
        if (!confirmations.use(token, id, ConfirmationPurpose.APPROVE_PROVISIONAL)) throw FilingError.CONFIRMATION_EXPIRED.exception()
        val filing = awaitingApproval(repo.existing(id))
        return doApprove(filing, "TELEGRAM", actor, ConfirmationPath.TELEGRAM_SECOND_BUTTON, expectedRowVersion = null)
    }

    private fun awaitingApproval(filing: Filing): Filing {
        if (filing.state != FilingState.AWAITING_APPROVAL) {
            throw FilingError.NOT_AWAITING_APPROVAL.exception(filing.labelParams("state" to filing.state))
        }
        return filing
    }

    private fun doApprove(
        filing: Filing,
        via: String,
        actor: String,
        path: ConfirmationPath,
        expectedRowVersion: Int?,
    ): Filing {
        val ok = repo.approve(filing.id, setOf(FilingState.AWAITING_APPROVAL), via, actor, expectedRowVersion)
        requireUpdated(ok, expectedRowVersion) { throw FilingError.CHANGED_MEANWHILE.exception(filing.labelParams()) }
        audit.record(
            actor,
            AuditAction.FILING_APPROVED,
            "filing",
            filing.id,
            mapOf(
                "via" to via,
                "payableHuf" to filing.payableHuf?.amount,
                "provisional" to filing.provisionalInputs,
                "confirmationPath" to path.name,
            ),
        )
        val approved = repo.existing(filing.id)
        // Sent to NAV for checking once, at the next tick; this files nothing (the owner's decision Q1).
        navSubmissions.opened(approved)
        return approved
    }

    private companion object {
        /** The random bytes of a second-button token (16 hex characters in the button's data). */
        const val TOKEN_BYTES = 8
    }
}
