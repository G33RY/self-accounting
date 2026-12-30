package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.HipaAdvance
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.HIPA_ADVANCE_PAID
import hu.gergoimre.selfaccounting.core.money.Forint
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock

/** `hipa_advance_paid`: one row per year, the advance the owner recorded. */
@Repository
class HipaAdvanceRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun find(year: Int): HipaAdvance? =
        dsl
            .select(HIPA_ADVANCE_PAID.AMOUNT_HUF, HIPA_ADVANCE_PAID.VERSION)
            .from(HIPA_ADVANCE_PAID)
            .where(HIPA_ADVANCE_PAID.YEAR.eq(year))
            .fetchOne { r ->
                HipaAdvance(
                    year,
                    Forint.of(checkNotNull(r.value1()) { "amount_huf is null" }),
                    checkNotNull(r.value2()) { "version is null" },
                )
            }

    /**
     * Writes [amountHuf] for [year] if the year is still at [expectedVersion] ([HipaAdvance.NONE_RECORDED]: no row yet) and
     * raises the version; false when another write got there first.
     */
    fun record(
        year: Int,
        amountHuf: BigDecimal,
        expectedVersion: Int,
    ): Boolean {
        val now = clock.instant().utc()
        val written =
            if (expectedVersion == HipaAdvance.NONE_RECORDED) {
                // Without a conflict target, a first write that lost the race to another does nothing, on any unique key.
                dsl
                    .insertInto(HIPA_ADVANCE_PAID)
                    .set(HIPA_ADVANCE_PAID.ID, Ids.of("hipa-advance-paid", year.toString()))
                    .set(HIPA_ADVANCE_PAID.YEAR, year)
                    .set(HIPA_ADVANCE_PAID.AMOUNT_HUF, amountHuf)
                    .set(HIPA_ADVANCE_PAID.CREATED_AT, now)
                    .set(HIPA_ADVANCE_PAID.UPDATED_AT, now)
                    .set(HIPA_ADVANCE_PAID.VERSION, 1)
                    .onConflictDoNothing()
                    .execute()
            } else {
                dsl
                    .update(HIPA_ADVANCE_PAID)
                    .set(HIPA_ADVANCE_PAID.AMOUNT_HUF, amountHuf)
                    .set(HIPA_ADVANCE_PAID.UPDATED_AT, now)
                    .set(HIPA_ADVANCE_PAID.VERSION, HIPA_ADVANCE_PAID.VERSION.plus(1))
                    .where(HIPA_ADVANCE_PAID.YEAR.eq(year).and(HIPA_ADVANCE_PAID.VERSION.eq(expectedVersion)))
                    .execute()
            }
        return written == 1
    }
}
