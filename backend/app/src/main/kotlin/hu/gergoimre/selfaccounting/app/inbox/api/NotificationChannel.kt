package hu.gergoimre.selfaccounting.app.inbox.api

import hu.gergoimre.selfaccounting.app.platform.common.Ids
import java.util.UUID

/**
 * An inline button under a message: an [action] the channel hands back when it is pressed, or a
 * link ([url]) that opens the app. Stored with the notification, so its JSON shape is kept.
 */
data class Button(
    val text: String,
    val callbackData: String? = null,
    val url: String? = null,
) {
    init {
        require((callbackData == null) != (url == null)) { "A button has either callback data or a URL" }
    }

    constructor(text: String, action: ButtonAction) : this(text, callbackData = action.encoded())
}

/**
 * What a pressed button asks for: `<action>:<subject id>[:<argument>]`, at most 64 bytes (Telegram's
 * callback_data limit). The module that sends the button names its action letters and handles them;
 * the inbox only carries them.
 */
data class ButtonAction(
    val action: String,
    val subjectId: UUID,
    val argument: String? = null,
) {
    init {
        require(ACTION.matches(action)) { "An action is one lower-case letter: $action" }
        require(argument == null || ARGUMENT.matches(argument)) { "An argument is up to 16 letters or digits" }
    }

    fun encoded(): String = listOfNotNull(action, subjectId.toString(), argument).joinToString(":")

    companion object {
        private val ACTION = Regex("[a-z]")
        private val ARGUMENT = Regex("[0-9A-Za-z]{1,16}")
        private const val WITHOUT_ARGUMENT = 2
        private const val WITH_ARGUMENT = 3

        /** A button press comes from outside, so anything malformed is null, not thrown. */
        fun parse(data: String): ButtonAction? {
            val parts = data.split(':')
            if (parts.size !in WITHOUT_ARGUMENT..WITH_ARGUMENT || !ACTION.matches(parts[0])) return null
            val subject = Ids.parseOrNull(parts[1]) ?: return null
            val argument = parts.getOrNull(2)
            if (argument != null && !ARGUMENT.matches(argument)) return null
            return ButtonAction(parts[0], subject, argument)
        }
    }
}

/** The channel that delivers notifications to the owner's phone (Telegram); the web inbox needs none. */
interface NotificationChannel {
    val enabled: Boolean

    /** @throws NotificationNotDelivered when the channel refused or could not be reached. */
    fun send(
        text: String,
        buttons: List<List<Button>>,
    )
}

class NotificationNotDelivered(
    message: String?,
    cause: Throwable,
) : RuntimeException(message, cause)
