package hu.gergoimre.selfaccounting.app.intake.internal

import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.isolatingFailure
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicies
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import io.swagger.v3.oas.annotations.media.Schema
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

enum class IntakeMailStatus { RECEIVED, PROCESSED, FAILED }

@Schema(description = "A mail taken in: stored, and processed now or retried later")
data class IntakeAccepted(
    val mailId: IntakeMailId,
    val status: IntakeMailStatus,
    @field:Schema(description = "What processing found, when this request processed the mail") val result: IntakeResult?,
)

/**
 * Mail delivered by the e-mail Worker, as retried work (docs/spring-platform-adoption.md §5.4, §7.2):
 * stored first, then processed at once; a failure is retried by the `intake-retry` sweep at the
 * `intake` policy's times and ends FAILED with an INTAKE_FAILED alert. A mail that cannot be parsed
 * fails at once, since the same bytes parse the same way.
 */
@Service
class IntakeMails(
    private val mails: IntakeMailRepository,
    private val intake: EmailIntakeService,
    private val policies: RetryPolicies,
    private val alerts: AlertService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Stores the mail under [intakeKey] (once) and processes it if it is due. */
    fun accept(
        raw: ByteArray,
        intakeKey: String,
        envelopeFrom: String?,
        envelopeTo: String?,
        deliveredBy: String,
    ): IntakeAccepted {
        val id = IntakeMailId(Ids.of(NAMESPACE, intakeKey))
        mails.insertIfAbsent(id, IntakeMail(raw, envelopeFrom, envelopeTo, deliveredBy), clock.instant())
        val result = if (mails.claim(id, clock.instant(), clock.instant().plus(LEASE))) process(id) else null
        return IntakeAccepted(id, status(id), result)
    }

    /** The sweep: every mail due again; returns how many were tried. */
    fun retryDue(): Int {
        val now = clock.instant()
        val due = mails.claimDue(now, now.plus(LEASE), BATCH)
        due.forEach { process(it) }
        return due.size
    }

    fun status(id: IntakeMailId): IntakeMailStatus = mails.status(id)

    /** One attempt at a claimed mail; the result when it worked. */
    private fun process(id: IntakeMailId): IntakeResult? {
        val mail = mails.get(id)
        return isolatingFailure {
            intake.receive(mail.raw, mail.envelopeFrom, mail.envelopeTo, mail.deliveredBy).also {
                mails.succeeded(id, clock.instant())
                mails.setStatus(id, IntakeMailStatus.PROCESSED, clock.instant())
            }
        }.onFailure { e ->
            if (e is MailParseException) {
                mails.abandoned(id, e.message, clock.instant())
                failed(id, mail.envelopeFrom, e.message)
            } else {
                // The retry boundary: whatever went wrong, the mail is kept and tried again by the policy.
                log.warn("Processing mail {} failed", id, e)
                val decision = mails.failed(id, policies.forName(POLICY_NAME, POLICY), e.message, clock.instant())
                if (decision == RetryDecision.GiveUp) failed(id, mail.envelopeFrom, e.message)
            }
        }.getOrNull()
    }

    private fun failed(
        id: IntakeMailId,
        envelopeFrom: String?,
        error: String?,
    ) {
        mails.setStatus(id, IntakeMailStatus.FAILED, clock.instant())
        val headers = runCatching { MimeParser.parse(mails.raw(id)) }.getOrNull()
        alerts.raise(
            code = "INTAKE_FAILED",
            severity = Severity.WARNING,
            text =
                Catalog.text(
                    "alert.INTAKE_FAILED",
                    "from" to (headers?.from?.firstOrNull() ?: envelopeFrom ?: "–"),
                    "subject" to (headers?.subject ?: "–"),
                    "error" to (error ?: "–"),
                ),
            dedupeKey = "intake-failed:$id",
        )
    }

    companion object {
        const val JOB = "intake-retry"
        private const val NAMESPACE = "intake-mail"
        private const val POLICY_NAME = "intake"
        private val POLICY = RetryPolicy(5, Duration.ofMinutes(1), Duration.ofHours(1))
        private val LEASE = Duration.ofMinutes(5)
        private const val BATCH = 20
    }
}
