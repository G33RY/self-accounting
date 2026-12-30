package hu.gergoimre.selfaccounting.app.platform.common

import hu.gergoimre.platform.core.error.ErrorType
import hu.gergoimre.platform.core.error.PlatformException
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.ERROR_PARAMS
import hu.gergoimre.selfaccounting.app.platform.i18n.wireParams
import hu.gergoimre.selfaccounting.core.Text

/**
 * A failure the owner sees. Its error's code is the catalog key of its [text]: the problem's `detail`
 * is that entry in the request's language (CatalogProblemLocalizer), with the text's parameters as the
 * problem's `params`; Telegram renders the same [text] in the owner's language. The exception message
 * is the English rendering, for the logs.
 */
open class AppException(
    type: ErrorType,
    val text: Text,
    cause: Throwable? = null,
) : PlatformException(type, text.english, mapOf(ERROR_PARAMS to wireParams(text.params)), cause) {
    init {
        require(type.code == text.key) { "Error ${type.code} carries the text ${text.key}" }
    }
}

/** This error, with the parameters its catalog entry names. */
fun ErrorType.exception(
    vararg params: Pair<String, Any?>,
    cause: Throwable? = null,
): AppException = exception(params.asList(), cause)

/** [exception] with its parameters as a list, for callers that assemble them (e.g. a filing's label and more). */
fun ErrorType.exception(
    params: List<Pair<String, Any?>>,
    cause: Throwable? = null,
): AppException = AppException(this, Catalog.text(code, params), cause)

/**
 * A refusal whose text is chosen at run time from several (why a sync or an ÁNYK export cannot run):
 * its code is the text's catalog key.
 */
fun Text.asError(status: Int): AppException = AppException(RefusalError(key, status), this)

private data class RefusalError(
    override val code: String,
    override val status: Int,
) : ErrorType
