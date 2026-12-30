package hu.gergoimre.selfaccounting.app.fx.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The fx module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class FxError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    RANGE_TOO_LONG("error.fx.rangeTooLong", 400),
    TO_BEFORE_FROM("error.fx.toBeforeFrom", 400),
}
