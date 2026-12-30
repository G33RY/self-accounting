package hu.gergoimre.selfaccounting.app.telegram.internal

import hu.gergoimre.selfaccounting.app.filing.api.EafaSubmitCommands
import hu.gergoimre.selfaccounting.app.filing.api.FilingButtons
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionService
import hu.gergoimre.selfaccounting.app.inbox.api.ButtonAction
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import org.springframework.stereotype.Component

/**
 * The owner's NAV buttons in Telegram: "Submit to NAV" asks for a confirmation, the confirmation
 * gives the submit command, and "Skip" skips the NAV submission. Each acts as the current actor.
 */
@Component
class TelegramNavButtons(
    private val navSubmitCommands: EafaSubmitCommands,
    private val navSubmissions: NavSubmissionService,
    private val messages: Messages,
) {
    /** The answer to [pressed]; null when it is not a NAV button. */
    fun press(pressed: ButtonAction): String? {
        val filingId = FilingId(pressed.subjectId)
        val argument = pressed.argument
        return when {
            pressed.action == FilingButtons.NAV_SUBMIT && argument == null -> {
                navSubmitCommands.offerFromTelegram(filingId, Actor.current())
                messages.forOwner("telegram.eafa.confirmSent")
            }

            pressed.action == FilingButtons.CONFIRM_NAV_SUBMIT && argument != null -> {
                navSubmitCommands.submitFromTelegram(filingId, argument, Actor.current())
                messages.forOwner("telegram.eafa.commandTaken")
            }

            pressed.action == FilingButtons.NAV_SKIP && argument == null -> {
                navSubmissions.skip(filingId, Actor.current(), ifMatch = null)
                messages.forOwner("telegram.eafa.skipped")
            }

            else -> {
                null
            }
        }
    }
}
