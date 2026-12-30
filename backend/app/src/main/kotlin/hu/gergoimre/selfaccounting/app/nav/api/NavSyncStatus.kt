package hu.gergoimre.selfaccounting.app.nav.api

import java.time.Instant

/** Whether NAV is connected and when the NAV sync last finished. */
interface NavSyncStatus {
    /** False while any NAV_* setting is missing: the sync only records a skip. */
    fun connected(): Boolean

    fun lastSyncAt(): Instant?
}
