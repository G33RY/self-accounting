package hu.gergoimre.selfaccounting.app.platform.alerts

import hu.gergoimre.selfaccounting.core.Text

/**
 * How the shared machinery (jobs, event delivery) tells the owner something went wrong in the
 * background. The inbox implements it; platform knows no module.
 */
interface OperationalAlerts {
    /** A warning on the alerts page and Telegram; nothing new while one with [dedupeKey] exists. */
    fun warn(
        code: String,
        text: Text,
        dedupeKey: String,
    )
}
