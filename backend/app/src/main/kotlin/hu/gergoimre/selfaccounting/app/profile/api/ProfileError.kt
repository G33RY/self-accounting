package hu.gergoimre.selfaccounting.app.profile.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The profile module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class ProfileError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    INVALID("error.profile.invalid", 400),
    REASON_REQUIRED("error.profile.reasonRequired", 400),
}
