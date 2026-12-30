package hu.gergoimre.selfaccounting.app.fx.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.app.fx.api.FxRate
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.FX_RATE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import hu.gergoimre.selfaccounting.core.fx.FxRate as CoreFxRate

/** The `fx_rate` rows: MNB's published rates, one per currency, day and source. */
@Repository
class FxRateRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun list(
        currency: String?,
        from: LocalDate,
        to: LocalDate,
    ): List<FxRate> =
        dsl
            .selectFrom(FX_RATE)
            .where(FX_RATE.RATE_DATE.between(from, to).and(currency?.let { FX_RATE.CURRENCY.eq(it) } ?: DSL.noCondition()))
            .orderBy(FX_RATE.RATE_DATE.desc(), FX_RATE.CURRENCY)
            .fetch { r ->
                FxRate(
                    checkNotNull(r.currency) { "currency is null" },
                    checkNotNull(r.rateDate) { "rate_date is null" },
                    checkNotNull(r.rate) { "rate is null" },
                    checkNotNull(r.unit) { "unit is null" },
                    checkNotNull(r.source) { "source is null" },
                )
            }

    /** Every stored MNB rate whose currency code is valid. */
    fun mnbRates(): List<CoreFxRate> =
        dsl
            .select(FX_RATE.CURRENCY, FX_RATE.RATE_DATE, FX_RATE.RATE, FX_RATE.UNIT)
            .from(FX_RATE)
            .where(FX_RATE.SOURCE.eq(MNB))
            .fetch { r ->
                CurrencyCode.ofOrNull(checkNotNull(r.value1()) { "currency is null" })?.let {
                    CoreFxRate(
                        it,
                        checkNotNull(r.value2()) { "rate_date is null" },
                        checkNotNull(r.value3()) { "rate is null" },
                        checkNotNull(r.value4()) { "unit is null" },
                    )
                }
            }.filterNotNull()

    /** Stores MNB's [rates], each replacing the one stored for its currency and day. */
    fun upsertMnb(rates: List<MnbRate>) {
        val now = clock.instant().utc()
        rates.forEach { rate -> upsertMnb(rate, now) }
    }

    private fun upsertMnb(
        rate: MnbRate,
        now: OffsetDateTime,
    ) {
        dsl
            .insertInto(FX_RATE)
            .set(FX_RATE.ID, Ids.of("fx-rate", "${rate.currency}/${rate.date}/$MNB"))
            .set(FX_RATE.CURRENCY, rate.currency)
            .set(FX_RATE.RATE_DATE, rate.date)
            .set(FX_RATE.RATE, rate.rate)
            .set(FX_RATE.UNIT, rate.unit)
            .set(FX_RATE.SOURCE, MNB)
            .set(FX_RATE.FETCHED_AT, now)
            .set(FX_RATE.CREATED_AT, now)
            .set(FX_RATE.UPDATED_AT, now)
            .onConflict(FX_RATE.CURRENCY, FX_RATE.RATE_DATE, FX_RATE.SOURCE)
            .doUpdate()
            .set(FX_RATE.RATE, DSL.excluded(FX_RATE.RATE))
            .set(FX_RATE.UNIT, DSL.excluded(FX_RATE.UNIT))
            .set(FX_RATE.FETCHED_AT, DSL.excluded(FX_RATE.FETCHED_AT))
            .set(FX_RATE.UPDATED_AT, DSL.excluded(FX_RATE.UPDATED_AT))
            .execute()
    }

    private companion object {
        const val MNB = "MNB"
    }
}
