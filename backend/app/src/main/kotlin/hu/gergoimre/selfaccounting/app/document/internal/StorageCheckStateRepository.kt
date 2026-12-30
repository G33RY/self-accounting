package hu.gergoimre.selfaccounting.app.document.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.STORAGE_CHECK_STATE
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock

/** The last document the daily storage check reached; the next batch starts after it. */
@Repository
class StorageCheckStateRepository(
    dsl: DSLContext,
    clock: Clock,
) {
    private val row = SingleRowTable(dsl, clock, STORAGE_CHECK_STATE)

    fun cursor(): DocumentId? = row.read(STORAGE_CHECK_STATE.CURSOR_ID)?.let(::DocumentId)

    fun setCursor(id: DocumentId) = row.write(STORAGE_CHECK_STATE.CURSOR_ID, id.value)
}
