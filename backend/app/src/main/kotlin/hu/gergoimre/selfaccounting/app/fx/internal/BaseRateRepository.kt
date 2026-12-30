package hu.gergoimre.selfaccounting.app.fx.internal

import hu.gergoimre.selfaccounting.app.platform.common.SingleRowTable
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BASE_RATE
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BASE_RATE_CHECK_STATE
import hu.gergoimre.selfaccounting.core.rules.BaseRateSegment
import hu.gergoimre.selfaccounting.core.rules.FetchedBaseRates
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant

/** The `base_rate` rows, MNB's last usable answer, and the day it was checked. */
@Repository
class BaseRateRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    private val state = SingleRowTable(dsl, clock, BASE_RATE_CHECK_STATE)

    /** The last usable answer, or null before the first one. */
    fun fetched(): FetchedBaseRates? {
        val checkedOn = state.read(BASE_RATE_CHECK_STATE.LAST_CHECKED_ON) ?: return null
        val segments =
            dsl.selectFrom(BASE_RATE).orderBy(BASE_RATE.EFFECTIVE_FROM).fetch { r ->
                BaseRateSegment(
                    checkNotNull(r.effectiveFrom) { "effective_from is null" },
                    checkNotNull(r.rate) { "rate is null" },
                )
            }
        return FetchedBaseRates(segments, checkedOn)
    }

    fun lastCheckedAt(): Instant? = state.read(BASE_RATE_CHECK_STATE.LAST_CHECKED_AT)?.toInstant()

    /** Replaces the stored answer with [fetched], all of it MNB's answer of one check. Call inside a transaction. */
    fun replace(fetched: FetchedBaseRates) {
        val now = clock.instant().utc()
        dsl.deleteFrom(BASE_RATE).execute()
        fetched.segments.forEach { segment ->
            dsl
                .insertInto(BASE_RATE)
                .set(BASE_RATE.EFFECTIVE_FROM, segment.from)
                .set(BASE_RATE.RATE, segment.rate)
                .set(BASE_RATE.FETCHED_AT, now)
                .set(BASE_RATE.CREATED_AT, now)
                .set(BASE_RATE.UPDATED_AT, now)
                .execute()
        }
        state.write(BASE_RATE_CHECK_STATE.LAST_CHECKED_ON, fetched.checkedOn)
        state.write(BASE_RATE_CHECK_STATE.LAST_CHECKED_AT, now)
    }
}
