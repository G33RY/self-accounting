package hu.gergoimre.selfaccounting.app.inbox.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The inbox module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class InboxError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    ALERT_NOT_FOUND("error.alert.notFound", 404),
    QUESTION_ANSWERED_MEANWHILE("error.question.answeredMeanwhile", 409),
    QUESTION_CLOSED("error.question.closed", 409),
    QUESTION_EMPTY_ANSWER("error.question.emptyAnswer", 400),
    QUESTION_NOT_FOUND("error.question.notFound", 404),
    QUESTION_UNKNOWN_OPTION("error.question.unknownOption", 400),
}
