package hu.gergoimre.selfaccounting.app.inbox.api

import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.inbox.internal.QuestionRepository
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.uuid
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.OffsetDateTime
import java.util.UUID

/** One answer button: [value] is stored as the answer, [label] is shown. */
data class QuestionOption(
    val value: String,
    val label: Text,
) {
    constructor(value: String, labelKey: String, vararg params: Pair<String, Any?>) : this(value, Catalog.text(labelKey, *params))
}

enum class QuestionStatus { OPEN, ANSWERED, CANCELLED }

data class Question(
    val id: QuestionId,
    val kind: String,
    val subjectType: String?,
    val subjectId: UUID?,
    val text: Text,
    /** Context shown under the question (e.g. why the classifier could not decide). */
    val details: List<Text>,
    val options: List<QuestionOption>,
    val status: QuestionStatus,
    val answer: String?,
    val answeredVia: String?,
    val answeredBy: String?,
    val answeredAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
)

/** Well-known question kinds, so handlers and the UI can tell them apart. */
object QuestionKind {
    const val MANUAL_ENTRY = "MANUAL_ENTRY"
    const val DOCUMENT_NOT_INVOICE = "DOCUMENT_NOT_INVOICE"
    const val EMAIL_WITHOUT_ATTACHMENT = "EMAIL_WITHOUT_ATTACHMENT"
    const val SELF_REVISION = "SELF_REVISION"
    const val PROFILE_RETROACTIVE = "PROFILE_RETROACTIVE"
    const val BINX_ACTIVITY = "BINX_ACTIVITY"
    const val YEAR_CHANGE = "YEAR_CHANGE"

    /** A VAT case core's classifier cannot decide; the answer is stored for the partner. */
    const val SUPPLIER_VAT_TREATMENT = "SUPPLIER_VAT_TREATMENT"

    /** Incoming money nobody recognised; the answer is stored for the counterparty. */
    const val BANK_CATEGORY = "BANK_CATEGORY"

    /** Two partners that may be the same one; the answer merges them or keeps them apart. */
    const val PARTNER_MERGE = "PARTNER_MERGE"
}

/**
 * Open questions to the owner. A question with options is sent to Telegram with one button per
 * option; free-text questions are answered on the web.
 */
@Service
class QuestionService(
    private val questions: QuestionRepository,
    private val notifications: NotificationService,
    private val audit: AuditLog,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
    private val messages: Messages,
) {
    /** Returns the new question, or null when one with [dedupeKey] already exists. */
    fun ask(
        kind: String,
        text: Text,
        options: List<QuestionOption> = emptyList(),
        dedupeKey: String? = null,
        subjectType: String? = null,
        subjectId: Identifier? = null,
        details: List<Text> = emptyList(),
    ): Question? {
        val question = questions.insert(kind, text, options, dedupeKey, subjectType, subjectId.uuid, details) ?: return null
        val buttons =
            question.options.mapIndexed {
                i,
                o,
                ->
                listOf(Button(messages.forOwner(o.label), ButtonAction(ANSWER_ACTION, question.id.value, i.toString())))
            }
        val suffix = if (buttons.isEmpty()) "\n" + messages.forOwner("telegram.question.answerOnWeb") else ""
        val body = (listOf("❓ ${messages.forOwner(question.text)}") + details.map { messages.forOwner(it) }).joinToString("\n")
        notifications.notify("question:${question.id}", "$body$suffix", buttons)
        return question
    }

    fun get(id: QuestionId): Question = questions.get(id) ?: throw InboxError.QUESTION_NOT_FOUND.exception("id" to id)

    fun list(status: QuestionStatus?): List<Question> = questions.list(status)

    /** An option question accepts only one of its option values; a free-text question any non-blank text. */
    fun answer(
        id: QuestionId,
        answer: String,
        via: String,
        actor: String,
    ): Question {
        val question = get(id)
        if (question.status != QuestionStatus.OPEN) throw InboxError.QUESTION_CLOSED.exception("id" to id, "status" to question.status)
        requireValidAnswer(question, answer)
        return checkNotNull(
            tx.execute {
                val stored =
                    questions.answer(id, answer, via, actor)
                        ?: throw InboxError.QUESTION_ANSWERED_MEANWHILE.exception("id" to id)
                audit.record(actor, AuditAction.QUESTION_ANSWER, "question", id, mapOf("answer" to answer, "via" to via))
                events.publish { stamp ->
                    QuestionAnswered(stored.id, stored.kind, stored.subjectId, answer, actor, stamp.eventId, stamp.occurredAt)
                }
                stored
            },
        )
    }

    private fun requireValidAnswer(
        question: Question,
        answer: String,
    ) {
        if (answer.isBlank()) throw InboxError.QUESTION_EMPTY_ANSWER.exception()
        if (question.options.isNotEmpty() && question.options.none { it.value == answer }) {
            throw InboxError.QUESTION_UNKNOWN_OPTION.exception("options" to question.options.joinToString { it.value })
        }
    }

    /** Closes open questions about a subject that no longer needs an answer (e.g. the invoice was filled in). */
    fun cancelOpen(
        subjectType: String,
        subjectId: Identifier,
        kind: String,
    ) {
        questions.cancelOpen(subjectType, subjectId.value, kind)
    }

    fun countOpen(): Int = questions.countOpen()

    /** The answer of the answered question of [kind] with [dedupeKey]; null while it is not answered. */
    fun answerOf(
        dedupeKey: String,
        kind: String,
    ): String? = questions.answerOf(dedupeKey, kind)

    companion object {
        /** An option's button; its argument is the option's index. */
        const val ANSWER_ACTION = "q"
    }
}
