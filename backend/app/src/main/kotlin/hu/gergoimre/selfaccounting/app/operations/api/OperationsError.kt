package hu.gergoimre.selfaccounting.app.operations.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The operations module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class OperationsError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    JOB_RUN_NOT_FOUND("error.jobRun.notFound", 404),
    CSP_REPORT_TOO_LARGE("error.cspReport.tooLarge", 413),
    CSP_REPORT_UNREADABLE("error.cspReport.unreadable", 400),
}
