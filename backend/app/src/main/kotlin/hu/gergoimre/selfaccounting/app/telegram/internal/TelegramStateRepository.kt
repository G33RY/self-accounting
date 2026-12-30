package hu.gergoimre.selfaccounting.app.telegram.internal

import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.TELEGRAM_STATE
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock

/** The poller's getUpdates offset, so a restart neither repeats nor skips an update. */
@Repository
class TelegramStateRepository(
    dsl: DSLContext,
    clock: Clock,
) {
    private val row = SingleRowTable(dsl, clock, TELEGRAM_STATE)

    fun updateOffset(): Long? = row.read(TELEGRAM_STATE.UPDATE_OFFSET)

    fun setUpdateOffset(offset: Long) = row.write(TELEGRAM_STATE.UPDATE_OFFSET, offset)
}
