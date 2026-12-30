package hu.gergoimre.selfaccounting.app.telegram.internal

import hu.gergoimre.platform.core.security.PrincipalKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingButtons
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.TelegramApproval
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.inbox.api.ButtonAction
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceButtons
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.app.platform.security.JdbcPrincipalDirectory
import hu.gergoimre.selfaccounting.app.platform.security.actingAs
import hu.gergoimre.selfaccounting.core.rules.ProvisionalInputs
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * What a Telegram update does: an approval or answer button, or a command. Only the configured chat
 * is obeyed; anything from another chat is dropped without an answer. Handling is idempotent, since
 * an update may be delivered again after a crash before its offset was stored.
 */
@Component
class TelegramUpdateHandler(
    private val telegram: TelegramClient,
    private val props: AppProperties,
    private val filings: FilingService,
    private val questions: QuestionService,
    private val alerts: AlertService,
    private val messages: Messages,
    private val invoices: InvoiceService,
    private val principals: JdbcPrincipalDirectory,
    private val navButtons: TelegramNavButtons,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun handle(update: TelegramUpdate) {
        if (update.chatId != props.telegram.chatId) {
            log.info("Ignoring Telegram update {} from an unknown chat", update.updateId)
            return
        }
        // The owner's chat acts as the owner, recorded as `telegram:<chatId>` (§4.2).
        actingAs(principals.owner("${Actor.TELEGRAM_PREFIX}${update.chatId}", PrincipalKind.SERVICE)) {
            val callbackId = update.callbackQueryId
            val data = update.callbackData
            when {
                callbackId != null && data != null -> telegram.answerCallbackQuery(callbackId, onCallback(data))
                update.text != null -> onCommand(update.text.trim())
            }
        }
    }

    private fun onCallback(data: String): String =
        try {
            ButtonAction.parse(data)?.let { navButtons.press(it) ?: press(it) } ?: messages.forOwner("telegram.unknownButton")
        } catch (e: AppException) {
            // The refusal is the answer to the button press; the state did not change.
            messages.forOwner("telegram.failed", "reason" to messages.forOwner(e.text))
        }

    private fun press(pressed: ButtonAction): String {
        val argument = pressed.argument
        return when {
            pressed.action == FilingButtons.APPROVE && argument == null -> {
                approve(FilingId(pressed.subjectId))
            }

            pressed.action == FilingButtons.CONFIRM_PROVISIONAL && argument != null -> {
                confirmProvisional(FilingId(pressed.subjectId), argument)
            }

            pressed.action == QuestionService.ANSWER_ACTION && argument?.toIntOrNull() != null -> {
                answer(QuestionId(pressed.subjectId), argument.toInt())
            }

            pressed.action == InvoiceButtons.CONFIRM && argument == null -> {
                confirmInvoice(InvoiceId(pressed.subjectId))
            }

            else -> {
                messages.forOwner("telegram.unknownButton")
            }
        }
    }

    private fun approve(filingId: FilingId): String =
        when (val result = filings.approveFromTelegram(filingId, Actor.current())) {
            is TelegramApproval.Approved -> {
                messages.forOwner("telegram.filing.approved", result.filing.labelParams())
            }

            is TelegramApproval.NeedsConfirmation -> {
                telegram.sendMessage(
                    "⚠️ " +
                        messages.forOwner(
                            "telegram.filing.provisionalConfirm",
                            result.filing.labelParams("minutes" to FilingService.CONFIRMATION_TTL.toMinutes()),
                        ) +
                        "\n" + result.filing.provisionalInputs.joinToString("\n") { "• ${messages.forOwner(ProvisionalInputs.label(it))}" },
                    listOf(
                        listOf(
                            Button(
                                messages.forOwner("telegram.button.approveProvisional"),
                                FilingButtons.confirmProvisional(result.filing.id, result.token),
                            ),
                        ),
                    ),
                )
                messages.forOwner("telegram.filing.needsConfirmation")
            }
        }

    private fun confirmProvisional(
        filingId: FilingId,
        token: String,
    ): String {
        val filing = filings.confirmProvisionalFromTelegram(filingId, token, Actor.current())
        return messages.forOwner("telegram.filing.approvedProvisional", filing.labelParams())
    }

    private fun answer(
        questionId: QuestionId,
        optionIndex: Int,
    ): String {
        val question = questions.get(questionId)
        val option = question.options.getOrNull(optionIndex) ?: return messages.forOwner("telegram.unknownAnswer")
        questions.answer(question.id, option.value, via = "TELEGRAM", actor = Actor.current())
        return messages.forOwner("telegram.answerRecorded", "answer" to messages.forOwner(option.label))
    }

    private fun confirmInvoice(invoiceId: InvoiceId): String {
        val invoice = invoices.confirm(invoiceId, overrideReason = null, via = "TELEGRAM", actor = Actor.current(), ifMatch = null).invoice
        return messages.forOwner("telegram.invoice.confirmed", "number" to (invoice.invoiceNumber ?: "–"))
    }

    private fun onCommand(text: String) {
        when (text.substringBefore(' ').substringBefore('@')) {
            "/start", "/allapot", "/status" -> {
                val awaiting = filings.list(null, includeSuperseded = false).count { it.state == FilingState.AWAITING_APPROVAL }
                telegram.sendMessage(
                    messages.forOwner(
                        "telegram.status",
                        "awaiting" to awaiting,
                        "questions" to questions.countOpen(),
                        "alerts" to alerts.list(includeAcked = false).size,
                    ) + "\n" + props.publicUrl,
                )
            }

            else -> {
                telegram.sendMessage(messages.forOwner("telegram.help"))
            }
        }
    }
}
