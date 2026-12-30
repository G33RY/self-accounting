package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The jobs' errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class JobError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    ALREADY_RUNNING("jobs.already_running", 409),
    NOT_FOUND("error.job.notFound", 404),
}
