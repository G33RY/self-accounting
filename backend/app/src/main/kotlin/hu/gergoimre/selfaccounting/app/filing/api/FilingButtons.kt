package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.selfaccounting.app.inbox.api.ButtonAction

/** The button actions on filing messages; the Telegram handler routes them back to [FilingService]. */
object FilingButtons {
    const val APPROVE = "a"

    /** The second button for a filing on provisional inputs; its argument is the single-use token. */
    const val CONFIRM_PROVISIONAL = "p"

    /** "Submit to NAV…": only sends the summary with the second button; it files nothing. */
    const val NAV_SUBMIT = "n"

    /** The second button that files the return with NAV; its argument is the single-use token. */
    const val CONFIRM_NAV_SUBMIT = "s"

    /** "Don't submit through the app". */
    const val NAV_SKIP = "k"

    fun approve(filingId: FilingId) = ButtonAction(APPROVE, filingId.value)

    fun confirmProvisional(
        filingId: FilingId,
        token: String,
    ) = ButtonAction(CONFIRM_PROVISIONAL, filingId.value, token)

    fun navSubmit(filingId: FilingId) = ButtonAction(NAV_SUBMIT, filingId.value)

    fun confirmNavSubmit(
        filingId: FilingId,
        token: String,
    ) = ButtonAction(CONFIRM_NAV_SUBMIT, filingId.value, token)

    fun navSkip(filingId: FilingId) = ButtonAction(NAV_SKIP, filingId.value)
}
