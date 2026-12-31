package hu.gergoimre.selfaccounting.app.asset.internal

import hu.gergoimre.selfaccounting.app.asset.api.Asset
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.asset.api.LostAssetLink
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.AssetRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.ASSET
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.ASSET_LOST_LINK
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.YearMonth
import java.util.UUID

/** The `asset` and `asset_lost_link` rows. */
@Repository
class AssetRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun find(id: AssetId): Asset? = dsl.selectFrom(ASSET).where(ASSET.ID.eq(id.value)).fetchOne(::asset)

    fun findAll(ids: Collection<AssetId>): List<Asset> =
        if (ids.isEmpty()) emptyList() else dsl.selectFrom(ASSET).where(ASSET.ID.`in`(ids.map { it.value })).fetch(::asset)

    /** Every asset, oldest in use first. */
    fun all(): List<Asset> = dsl.selectFrom(ASSET).orderBy(ASSET.IN_USE_FROM, ASSET.NAME, ASSET.ID).fetch(::asset)

    fun insert(asset: Asset) {
        val now = clock.instant().utc()
        dsl
            .insertInto(ASSET)
            .set(ASSET.ID, asset.id.value)
            .set(ASSET.NAME, asset.name)
            .set(ASSET.KIND, asset.kind.name)
            .set(ASSET.IN_USE_FROM, asset.inUseFrom.atDay(1))
            .set(ASSET.DISPOSED_ON, asset.disposedOn)
            .set(ASSET.VERSION, asset.version)
            .set(ASSET.CREATED_AT, now)
            .set(ASSET.UPDATED_AT, now)
            .execute()
    }

    /** Writes [asset] over the row at [expectedVersion] and raises the version; false when another write got there first. */
    fun update(
        asset: Asset,
        expectedVersion: Int,
    ): Boolean =
        dsl
            .update(ASSET)
            .set(ASSET.NAME, asset.name)
            .set(ASSET.KIND, asset.kind.name)
            .set(ASSET.IN_USE_FROM, asset.inUseFrom.atDay(1))
            .set(ASSET.DISPOSED_ON, asset.disposedOn)
            .set(ASSET.VERSION, expectedVersion + 1)
            .set(ASSET.UPDATED_AT, clock.instant().utc())
            .where(ASSET.ID.eq(asset.id.value).and(ASSET.VERSION.eq(expectedVersion)))
            .execute() == 1

    fun delete(id: AssetId) {
        dsl.deleteFrom(ASSET).where(ASSET.ID.eq(id.value)).execute()
    }

    fun recordLost(
        assetId: AssetId,
        invoiceId: UUID,
        direction: AssetLinkDirection,
    ) {
        dsl
            .insertInto(ASSET_LOST_LINK)
            .set(ASSET_LOST_LINK.ASSET_ID, assetId.value)
            .set(ASSET_LOST_LINK.INVOICE_ID, invoiceId)
            .set(ASSET_LOST_LINK.DIRECTION, direction.name)
            .set(ASSET_LOST_LINK.RECORDED_AT, clock.instant().utc())
            .onConflictDoNothing()
            .execute()
    }

    fun lostLinks(): List<LostAssetLink> =
        dsl.selectFrom(ASSET_LOST_LINK).orderBy(ASSET_LOST_LINK.RECORDED_AT).fetch { r ->
            LostAssetLink(
                AssetId(checkNotNull(r.assetId) { "asset_id is null" }),
                checkNotNull(r.invoiceId) { "invoice_id is null" },
                AssetLinkDirection.valueOf(checkNotNull(r.direction) { "direction is null" }),
                checkNotNull(r.recordedAt) { "recorded_at is null" }.toInstant(),
            )
        }

    /** Removes the lost links of [assetId] on [invoiceId]; how many there were. */
    fun clearLost(
        assetId: AssetId,
        invoiceId: UUID,
    ): Int =
        dsl
            .deleteFrom(ASSET_LOST_LINK)
            .where(ASSET_LOST_LINK.ASSET_ID.eq(assetId.value).and(ASSET_LOST_LINK.INVOICE_ID.eq(invoiceId)))
            .execute()

    private fun asset(r: AssetRecord) =
        Asset(
            AssetId(checkNotNull(r.id) { "id is null" }),
            checkNotNull(r.name) { "name is null" },
            CapitalAssetKind.valueOf(checkNotNull(r.kind) { "kind is null" }),
            YearMonth.from(checkNotNull(r.inUseFrom) { "in_use_from is null" }),
            r.disposedOn,
            checkNotNull(r.version) { "version is null" },
            checkNotNull(r.createdAt) { "created_at is null" }.toInstant(),
        )
}
