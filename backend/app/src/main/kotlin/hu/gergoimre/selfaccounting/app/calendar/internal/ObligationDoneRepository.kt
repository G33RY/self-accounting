package hu.gergoimre.selfaccounting.app.calendar.internal

import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.OBLIGATION_DONE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock

/** The `obligation_done` rows: obligations the owner marked done by hand. */
@Repository
class ObligationDoneRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    /** The owner's reason by obligation key. */
    fun reasons(): Map<String, String> =
        dsl
            .select(OBLIGATION_DONE.OBLIGATION_KEY, OBLIGATION_DONE.REASON)
            .from(OBLIGATION_DONE)
            .fetch { (key, reason) ->
                checkNotNull(key) { "obligation_key is null" } to checkNotNull(reason) { "reason is null" }
            }.toMap()

    /** Marks [key] done, or replaces who marked it, why and when. */
    fun markDone(
        key: String,
        reason: String,
        actor: String,
    ) {
        val now = clock.instant().utc()
        dsl
            .insertInto(OBLIGATION_DONE)
            .set(OBLIGATION_DONE.ID, Ids.of(NAMESPACE, key))
            .set(OBLIGATION_DONE.OBLIGATION_KEY, key)
            .set(OBLIGATION_DONE.DONE_BY, actor)
            .set(OBLIGATION_DONE.REASON, reason)
            .set(OBLIGATION_DONE.DONE_AT, now)
            .set(OBLIGATION_DONE.CREATED_AT, now)
            .set(OBLIGATION_DONE.UPDATED_AT, now)
            .onConflict(OBLIGATION_DONE.OBLIGATION_KEY)
            .doUpdate()
            .set(OBLIGATION_DONE.DONE_BY, DSL.excluded(OBLIGATION_DONE.DONE_BY))
            .set(OBLIGATION_DONE.REASON, DSL.excluded(OBLIGATION_DONE.REASON))
            .set(OBLIGATION_DONE.DONE_AT, DSL.excluded(OBLIGATION_DONE.DONE_AT))
            .set(OBLIGATION_DONE.UPDATED_AT, DSL.excluded(OBLIGATION_DONE.UPDATED_AT))
            .execute()
    }

    fun undo(key: String) {
        dsl.deleteFrom(OBLIGATION_DONE).where(OBLIGATION_DONE.OBLIGATION_KEY.eq(key)).execute()
    }

    private companion object {
        const val NAMESPACE = "obligation-done"
    }
}
