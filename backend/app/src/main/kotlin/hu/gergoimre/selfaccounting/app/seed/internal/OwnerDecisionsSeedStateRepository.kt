package hu.gergoimre.selfaccounting.app.seed.internal

import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.OWNER_DECISIONS_SEED_STATE
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock

/** The version of the owner decisions file (OWNER_DECISIONS_FILE) last loaded. */
@Repository
class OwnerDecisionsSeedStateRepository(
    dsl: DSLContext,
    clock: Clock,
) {
    private val row = SingleRowTable(dsl, clock, OWNER_DECISIONS_SEED_STATE)

    fun version(): Int? = row.read(OWNER_DECISIONS_SEED_STATE.VERSION)

    fun setVersion(version: Int) = row.write(OWNER_DECISIONS_SEED_STATE.VERSION, version)
}
