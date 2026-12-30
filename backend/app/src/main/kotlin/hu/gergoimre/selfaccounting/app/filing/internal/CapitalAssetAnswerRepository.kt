package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAdjustmentKind
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAnswer
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAnswerState
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.CAPITAL_ASSET_ADJUSTMENT_ANSWER
import hu.gergoimre.selfaccounting.core.money.Forint
import org.jooq.Condition
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate

/** Which capital asset question an answer belongs to. */
sealed interface CapitalAssetAnswerKey {
    /** What the audit log and the return's inputs name the question by. */
    fun details(): Map<String, Any?>

    /** Leaving the VAT scheme, by the first day of the exemption. */
    data class SchemeExit(
        val exitDate: LocalDate,
    ) : CapitalAssetAnswerKey {
        override fun details() = mapOf("exitDate" to exitDate)
    }

    /** Selling a marked asset, by the sale line. */
    data class AssetSale(
        val invoiceId: InvoiceId,
        val lineNo: Int,
    ) : CapitalAssetAnswerKey {
        override fun details() = mapOf("saleInvoiceId" to invoiceId, "lineNo" to lineNo)
    }
}

/** `capital_asset_adjustment_answer`: one row per answered capital asset question. */
@Repository
class CapitalAssetAnswerRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun find(key: CapitalAssetAnswerKey): CapitalAssetAnswerState? =
        dsl
            .selectFrom(CAPITAL_ASSET_ADJUSTMENT_ANSWER)
            .where(where(key))
            .fetchOne { r ->
                CapitalAssetAnswerState(
                    CapitalAssetAnswer(
                        CapitalAssetAdjustmentKind.valueOf(checkNotNull(r.adjustment) { "adjustment is null" }),
                        r.baseHuf?.let(Forint::of),
                        r.taxHuf?.let(Forint::of),
                    ),
                    checkNotNull(r.version) { "version is null" },
                )
            }

    /**
     * Writes [answer] for [key] if it is still at [expectedVersion] ([CapitalAssetAnswerState.NONE_RECORDED]: no row
     * yet) and raises the version; false when another write got there first.
     */
    fun record(
        key: CapitalAssetAnswerKey,
        answer: CapitalAssetAnswer,
        expectedVersion: Int,
    ): Boolean {
        val now = clock.instant().utc()
        val base = answer.baseHuf?.amount
        val tax = answer.taxHuf?.amount
        val written =
            if (expectedVersion == CapitalAssetAnswerState.NONE_RECORDED) {
                // Without a conflict target, a first write that lost the race to another does nothing, on any unique key.
                dsl
                    .insertInto(CAPITAL_ASSET_ADJUSTMENT_ANSWER)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.ID, Ids.of("capital-asset-adjustment-answer", key.toString()))
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.SCHEME_EXIT_DATE, (key as? CapitalAssetAnswerKey.SchemeExit)?.exitDate)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.SALE_INVOICE_ID, (key as? CapitalAssetAnswerKey.AssetSale)?.invoiceId?.value)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.SALE_LINE_NO, (key as? CapitalAssetAnswerKey.AssetSale)?.lineNo)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.ADJUSTMENT, answer.adjustment.name)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.BASE_HUF, base)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.TAX_HUF, tax)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.VERSION, 1)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.CREATED_AT, now)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.UPDATED_AT, now)
                    .onConflictDoNothing()
                    .execute()
            } else {
                dsl
                    .update(CAPITAL_ASSET_ADJUSTMENT_ANSWER)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.ADJUSTMENT, answer.adjustment.name)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.BASE_HUF, base)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.TAX_HUF, tax)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.UPDATED_AT, now)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.VERSION, CAPITAL_ASSET_ADJUSTMENT_ANSWER.VERSION.plus(1))
                    .where(where(key).and(CAPITAL_ASSET_ADJUSTMENT_ANSWER.VERSION.eq(expectedVersion)))
                    .execute()
            }
        return written == 1
    }

    private fun where(key: CapitalAssetAnswerKey): Condition =
        when (key) {
            is CapitalAssetAnswerKey.SchemeExit -> {
                CAPITAL_ASSET_ADJUSTMENT_ANSWER.SCHEME_EXIT_DATE.eq(key.exitDate)
            }

            is CapitalAssetAnswerKey.AssetSale -> {
                CAPITAL_ASSET_ADJUSTMENT_ANSWER.SALE_INVOICE_ID
                    .eq(key.invoiceId.value)
                    .and(CAPITAL_ASSET_ADJUSTMENT_ANSWER.SALE_LINE_NO.eq(key.lineNo))
            }
        }
}
