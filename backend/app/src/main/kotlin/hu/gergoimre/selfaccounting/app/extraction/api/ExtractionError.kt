package hu.gergoimre.selfaccounting.app.extraction.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The extraction module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class ExtractionError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    REEXTRACT_ALREADY_ACCEPTED("error.reextract.alreadyAccepted", 409),
    REEXTRACT_FAILED("error.reextract.failed", 409),
    REEXTRACT_NOT_CONFIGURED("error.reextract.notConfigured", 409),
    REEXTRACT_NOT_FOUND("error.reextract.notFound", 404),
    REEXTRACT_NOT_INVOICE("error.reextract.notInvoice", 409),
    REEXTRACT_NO_DOCUMENT("error.reextract.noDocument", 409),
    REEXTRACT_NO_FIELDS("error.reextract.noFields", 400),
    REEXTRACT_UNREADABLE_TYPE("error.reextract.unreadableType", 409),
}
