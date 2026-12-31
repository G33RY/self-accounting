package hu.gergoimre.selfaccounting.app.asset.api

import hu.gergoimre.selfaccounting.app.asset.internal.AssetRepository
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * The asset register's rows, for the modules above it: the invoice module checks a line's link target here and
 * records the links a NAV re-read lost; filing reads the assets its questions ask about. It knows no invoice line:
 * those come through [AssetLines].
 */
@Component
class AssetRecords(
    private val repository: AssetRepository,
) {
    fun find(id: AssetId): Asset? = repository.find(id)

    fun findAll(ids: Collection<AssetId>): List<Asset> = repository.findAll(ids)

    fun all(): List<Asset> = repository.all()

    /** Records that a NAV re-read of [invoiceId] found no line to carry its [direction] link to [assetId]. */
    fun recordLost(
        assetId: AssetId,
        invoiceId: UUID,
        direction: AssetLinkDirection,
    ) = repository.recordLost(assetId, invoiceId, direction)

    /** The links a NAV re-read lost and the owner has not linked again or dismissed. */
    fun lostLinks(): List<LostAssetLink> = repository.lostLinks()

    /** The owner linked a line of [invoiceId] to [assetId] again: its lost link is settled. */
    fun relinked(
        assetId: AssetId,
        invoiceId: UUID,
    ) {
        repository.clearLost(assetId, invoiceId)
    }
}
