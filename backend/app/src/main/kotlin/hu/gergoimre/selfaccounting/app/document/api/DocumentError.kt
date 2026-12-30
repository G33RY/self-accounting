package hu.gergoimre.selfaccounting.app.document.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The document module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class DocumentError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    FILE_MISSING("error.document.fileMissing", 404),
    UNSUPPORTED_TYPE("error.document.unsupportedType", 400),
    NOT_FOUND("error.document.notFound", 404),
    NO_FILE("error.document.noFile", 400),
}
