package hu.gergoimre.selfaccounting.app.calendar.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The calendar module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class CalendarError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    OBLIGATION_REASON_REQUIRED("error.obligation.reasonRequired", 400),
    OBLIGATION_UNKNOWN_KEY("error.obligation.unknownKey", 400),
}
