package hu.gergoimre.selfaccounting.app.intake.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The intake module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class IntakeError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    EMPTY("error.intake.empty", 400),
    TOO_LARGE("error.intake.tooLarge", 413),
}
