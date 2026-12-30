package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.NAV_SYNC_STATE
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

/** How far the NAV sync got and when it last finished. */
@Repository
class NavSyncStateRepository(
    dsl: DSLContext,
    clock: Clock,
) {
    private val row = SingleRowTable(dsl, clock, NAV_SYNC_STATE)

    fun syncedUntil(): LocalDate? = row.read(NAV_SYNC_STATE.SYNCED_UNTIL)

    fun setSyncedUntil(date: LocalDate) = row.write(NAV_SYNC_STATE.SYNCED_UNTIL, date)

    fun lastSyncAt(): Instant? = row.read(NAV_SYNC_STATE.LAST_SYNC_AT)?.toInstant()

    fun setLastSyncAt(at: Instant) = row.write(NAV_SYNC_STATE.LAST_SYNC_AT, at.utc())
}
