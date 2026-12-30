package hu.gergoimre.selfaccounting.app.fx.api

import java.time.Instant

/** When the MNB rates were last fetched. */
interface MnbFetchStatus {
    fun lastFetchAt(): Instant?
}
