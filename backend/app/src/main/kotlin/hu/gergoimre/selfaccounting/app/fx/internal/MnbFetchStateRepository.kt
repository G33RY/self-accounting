package hu.gergoimre.selfaccounting.app.fx.internal

import hu.gergoimre.selfaccounting.app.fx.api.MnbFetchStatus
import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.MNB_FETCH_STATE
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant

/** When the MNB rates were last fetched. */
@Repository
class MnbFetchStateRepository(
    dsl: DSLContext,
    clock: Clock,
) : MnbFetchStatus {
    private val row = SingleRowTable(dsl, clock, MNB_FETCH_STATE)

    override fun lastFetchAt(): Instant? = row.read(MNB_FETCH_STATE.LAST_FETCH_AT)?.toInstant()

    fun setLastFetchAt(at: Instant) = row.write(MNB_FETCH_STATE.LAST_FETCH_AT, at.utc())
}
