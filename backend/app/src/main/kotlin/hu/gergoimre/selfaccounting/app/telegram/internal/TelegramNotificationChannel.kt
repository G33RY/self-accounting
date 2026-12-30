package hu.gergoimre.selfaccounting.app.telegram.internal

import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationChannel
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationNotDelivered
import org.springframework.stereotype.Component

/** The inbox's notifications, delivered as bot messages. */
@Component
class TelegramNotificationChannel(
    private val telegram: TelegramClient,
) : NotificationChannel {
    override val enabled: Boolean get() = telegram.enabled

    override fun send(
        text: String,
        buttons: List<List<Button>>,
    ) {
        try {
            telegram.sendMessage(text, buttons)
        } catch (e: TelegramException) {
            throw NotificationNotDelivered(e.message, e)
        }
    }
}
