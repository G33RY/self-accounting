package hu.gergoimre.selfaccounting.app.intake.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.DocumentSource
import hu.gergoimre.selfaccounting.app.document.api.EmailOrigin
import hu.gergoimre.selfaccounting.app.document.api.FileTypes
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.document.api.StoreResult
import hu.gergoimre.selfaccounting.app.document.api.UnsupportedFileException
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Service

data class IntakeResult(
    val documentIds: List<DocumentId>,
    val duplicateDocumentIds: List<DocumentId>,
    val skippedAttachments: List<String>,
    val navNotice: Boolean,
    /** A notice from another state sender (gov.hu): an alert, no document stored. */
    val govNotice: Boolean,
    val alertId: AlertId?,
    val questionId: QuestionId?,
)

/**
 * Mail sent or forwarded to the intake address: the edge Worker posts the raw message here. Invoices are taken
 * from the attachments; a NAV notice (tárhely értesítés) becomes a critical alert because the NAV
 * tárhely has no API and the owner must read it there; mail from any other state sender (gov.hu,
 * e.g. Ügyfélkapu+, KAÜ) is a warning alert, never a document; a mail with nothing usable becomes a
 * question.
 */
@Service
class EmailIntakeService(
    private val props: AppProperties,
    private val documents: DocumentService,
    private val alerts: AlertService,
    private val questions: QuestionService,
    private val audit: AuditLog,
) {
    fun receive(
        raw: ByteArray,
        envelopeFrom: String?,
        envelopeTo: String?,
        actor: String,
    ): IntakeResult {
        val mail = MimeParser.parse(raw)
        val mailKey = mail.messageId ?: sha256Hex(raw)
        val origin = EmailOrigin(from = mail.from.firstOrNull() ?: envelopeFrom, subject = mail.subject, messageId = mail.messageId)
        audit.record(
            actor,
            AuditAction.EMAIL_RECEIVED,
            details =
                mapOf(
                    "from" to origin.from,
                    "envelopeFrom" to envelopeFrom,
                    "envelopeTo" to envelopeTo,
                    "subject" to mail.subject,
                ),
        )

        if (isFrom(mail, envelopeFrom, props.intake.navSenderDomains)) {
            val alert = notice("NAV_NOTICE", Severity.CRITICAL, "nav-notice:$mailKey", mail, origin)
            return IntakeResult(
                emptyList(),
                emptyList(),
                emptyList(),
                navNotice = true,
                govNotice = false,
                alertId = alert,
                questionId = null,
            )
        }
        if (isFrom(mail, envelopeFrom, props.intake.govSenderDomains)) {
            val alert = notice("GOV_NOTICE", Severity.WARNING, "gov-notice:$mailKey", mail, origin)
            return IntakeResult(
                emptyList(),
                emptyList(),
                emptyList(),
                navNotice = false,
                govNotice = true,
                alertId = alert,
                questionId = null,
            )
        }

        val results = mail.attachments.map { it to store(it, origin, actor) }
        val kept = results.mapNotNull { it.second }
        val stored = kept.filter { !it.duplicate }.map { it.document.id }
        val duplicates = kept.filter { it.duplicate }.map { it.document.id }
        val skipped = results.filter { it.second == null }.map { (attachment, _) -> attachment.fileName ?: "(${attachment.contentType})" }
        val questionId = if (stored.isEmpty() && duplicates.isEmpty()) askWhatToDo(mail, origin, mailKey) else null
        return IntakeResult(stored, duplicates, skipped, navNotice = false, govNotice = false, alertId = null, questionId = questionId)
    }

    /** A mail with no invoice file in it: the owner is asked what it is. */
    private fun askWhatToDo(
        mail: ParsedMail,
        origin: EmailOrigin,
        mailKey: String,
    ): QuestionId? =
        questions
            .ask(
                kind = QuestionKind.EMAIL_WITHOUT_ATTACHMENT,
                text = Catalog.text("question.EMAIL_WITHOUT_ATTACHMENT", "subject" to (mail.subject ?: "–"), "from" to origin.from),
                options = emptyList(),
                dedupeKey = "email-no-attachment:$mailKey",
            )?.id

    /** A notice from a state sender as an alert [code] (catalog key `alert.<code>`); its id when it is new. */
    private fun notice(
        code: String,
        severity: Severity,
        dedupeKey: String,
        mail: ParsedMail,
        origin: EmailOrigin,
    ): AlertId? =
        alerts
            .raise(
                code = code,
                severity = severity,
                text = Catalog.text("alert.$code", "subject" to (mail.subject ?: "–"), "from" to origin.from),
                dedupeKey = dedupeKey,
            )?.id

    /** The attachment as a document; null when it is skipped, being no invoice file. */
    private fun store(
        attachment: MailAttachment,
        origin: EmailOrigin,
        actor: String,
    ): StoreResult? {
        // Inline images without a file name are signatures and logos, not invoices.
        if (attachment.inline && attachment.fileName == null) return null
        if (FileTypes.detect(attachment.bytes, attachment.fileName, attachment.contentType) == null) return null
        return try {
            documents.store(
                IncomingFile(attachment.bytes, attachment.fileName, attachment.contentType),
                DocumentSource.EMAIL,
                origin,
                actor,
            )
        } catch (_: UnsupportedFileException) {
            null
        }
    }

    /** Any sender address (From, Sender, envelope) is at one of [domains] or a subdomain of it. */
    private fun isFrom(
        mail: ParsedMail,
        envelopeFrom: String?,
        domains: List<String>,
    ): Boolean {
        val senders = mail.from + mail.otherSenders + listOfNotNull(envelopeFrom?.lowercase())
        return senders.any { address ->
            val domain =
                address
                    .substringAfterLast('@', "")
                    .trim()
                    .trimEnd('>')
                    .lowercase()
            domains.any { d -> domain == d.lowercase() || domain.endsWith(".${d.lowercase()}") }
        }
    }
}
