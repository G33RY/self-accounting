package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetId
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

    /** Selling an asset of the register, by the asset and the sale invoice (one asset per sale line, one live sale per asset). */
    data class AssetSale(
        val assetId: AssetId,
        val saleInvoiceId: InvoiceId,
    ) : CapitalAssetAnswerKey {
        override fun details() = mapOf("assetId" to assetId, "saleInvoiceId" to saleInvoiceId)
    }
}

/** An answer as stored, with the hash of the question it answered: a question that changed since is asked again. */
data class StoredCapitalAssetAnswer(
    val state: CapitalAssetAnswerState,
    val questionHash: String,
)

/** `capital_asset_adjustment_answer`: one row per answered capital asset question. */
@Repository
class CapitalAssetAnswerRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun find(key: CapitalAssetAnswerKey): StoredCapitalAssetAnswer? =
        dsl
            .selectFrom(CAPITAL_ASSET_ADJUSTMENT_ANSWER)
            .where(where(key))
            .fetchOne { r ->
                StoredCapitalAssetAnswer(
                    CapitalAssetAnswerState(
                        CapitalAssetAnswer(
                            CapitalAssetAdjustmentKind.valueOf(checkNotNull(r.adjustment) { "adjustment is null" }),
                            r.baseHuf?.let(Forint::of),
                            r.taxHuf?.let(Forint::of),
                        ),
                        checkNotNull(r.version) { "version is null" },
                    ),
                    checkNotNull(r.questionHash) { "question_hash is null" },
                )
            }

    /** Whether the owner answered the question of a sale of [assetId], for any sale. */
    fun answeredSale(assetId: AssetId): Boolean =
        dsl.fetchExists(CAPITAL_ASSET_ADJUSTMENT_ANSWER, CAPITAL_ASSET_ADJUSTMENT_ANSWER.ASSET_ID.eq(assetId.value))

    /**
     * Writes [answer] to the question of [questionHash] for [key] if it is still at [expectedVersion]
     * ([CapitalAssetAnswerState.NONE_RECORDED]: no row yet) and raises the version; false when another write got there first.
     */
    fun record(
        key: CapitalAssetAnswerKey,
        answer: CapitalAssetAnswer,
        questionHash: String,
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
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.ASSET_ID, (key as? CapitalAssetAnswerKey.AssetSale)?.assetId?.value)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.SALE_INVOICE_ID, (key as? CapitalAssetAnswerKey.AssetSale)?.saleInvoiceId?.value)
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.QUESTION_HASH, questionHash)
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
                    .set(CAPITAL_ASSET_ADJUSTMENT_ANSWER.QUESTION_HASH, questionHash)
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
                CAPITAL_ASSET_ADJUSTMENT_ANSWER.ASSET_ID
                    .eq(key.assetId.value)
                    .and(CAPITAL_ASSET_ADJUSTMENT_ANSWER.SALE_INVOICE_ID.eq(key.saleInvoiceId.value))
            }
        }
}
