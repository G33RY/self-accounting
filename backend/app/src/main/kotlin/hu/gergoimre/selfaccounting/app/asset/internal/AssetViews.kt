package hu.gergoimre.selfaccounting.app.asset.internal

import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.asset.api.Asset
import hu.gergoimre.selfaccounting.app.asset.api.AssetDeduction
import hu.gergoimre.selfaccounting.app.asset.api.AssetDeductions
import hu.gergoimre.selfaccounting.app.asset.api.AssetInvoiceLine
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.asset.api.AssetLines
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.asset.api.AssetLostLink
import hu.gergoimre.selfaccounting.app.asset.api.AssetPurchaseLine
import hu.gergoimre.selfaccounting.app.asset.api.AssetSale
import hu.gergoimre.selfaccounting.app.asset.api.AssetStatus
import hu.gergoimre.selfaccounting.app.asset.api.AssetView
import hu.gergoimre.selfaccounting.core.money.Forint
import org.springframework.stereotype.Component

/**
 * Assets as the library shows them: each with the lines that name it, the VAT its live purchase lines deducted
 * (unknown while one of them is), its status and the links NAV re-reads lost. One VAT build and one line read for all.
 */
@Component
class AssetViews(
    private val repository: AssetRepository,
    private val lines: AssetLines,
    private val deductions: AssetDeductions,
) {
    fun of(assets: List<Asset>): List<AssetView> {
        if (assets.isEmpty()) return emptyList()
        val named = lines.naming(assets.map { it.id }).groupBy { it.assetId }
        val deducted =
            deductions.of(
                named.values
                    .flatten()
                    .filter { it.direction == AssetLinkDirection.PURCHASE && it.live }
                    .map { it.ref },
            )
        val ids = assets.map { it.id }.toSet()
        val lost = repository.lostLinks().filter { it.assetId in ids }
        val numbers = lines.invoiceNumbers(lost.map { it.invoiceId })
        val lostOf = lost.groupBy { it.assetId }
        return assets.map { asset ->
            val own = named[asset.id].orEmpty()
            val purchases = own.filter { it.direction == AssetLinkDirection.PURCHASE }.map { purchase(it, deducted) }
            val sale = own.firstOrNull { it.direction == AssetLinkDirection.SALE && it.live }
            val live = purchases.filter { it.live }
            val unknown = live.firstNotNullOfOrNull { it.deductedVatUnknown }
            AssetView(
                id = asset.id,
                name = asset.name,
                kind = asset.kind,
                inUseFrom = asset.inUseFrom,
                adjustmentPeriodEnd = asset.kind.lastAdjustmentMonth(asset.inUseFrom),
                status = status(asset, sale),
                disposedOn = asset.disposedOn,
                purchases = purchases,
                deductedVatHuf = if (unknown != null) null else live.map { checkNotNull(it.deductedVatHuf) }.sum(Forint.HUF),
                deductedVatUnknown = unknown,
                noLivePurchaseLine = live.isEmpty(),
                sale =
                    sale?.let {
                        AssetSale(
                            it.ref.invoiceId,
                            it.invoiceNumber,
                            it.partnerName,
                            it.ref.lineNo,
                            it.description,
                            it.issueDate,
                        )
                    },
                lostLinks =
                    lostOf[asset.id].orEmpty().map {
                        AssetLostLink(
                            it.invoiceId,
                            numbers[it.invoiceId],
                            it.direction,
                            it.recordedAt,
                        )
                    },
                version = asset.version,
            )
        }
    }

    /** SOLD follows a live sale line and is never stored; DISPOSED is the owner's. */
    private fun status(
        asset: Asset,
        sale: AssetInvoiceLine?,
    ): AssetStatus =
        when {
            sale != null -> AssetStatus.SOLD
            asset.disposedOn != null -> AssetStatus.DISPOSED
            else -> AssetStatus.IN_USE
        }

    private fun purchase(
        line: AssetInvoiceLine,
        deducted: Map<AssetLineRef, AssetDeduction>,
    ): AssetPurchaseLine {
        val deduction = deducted[line.ref]
        return AssetPurchaseLine(
            invoiceId = line.ref.invoiceId,
            invoiceNumber = line.invoiceNumber,
            partnerName = line.partnerName,
            lineNo = line.ref.lineNo,
            description = line.description,
            issueDate = line.issueDate,
            live = line.live,
            deductedVatHuf = if (line.live) deduction?.deductedVatHuf else null,
            deductedVatUnknown = if (line.live) deduction?.unknownReason else LINE_CANCELLED,
        )
    }

    private companion object {
        /** Why a cancelled or reversed purchase line shows no deducted VAT. */
        const val LINE_CANCELLED = "LINE_CANCELLED"
    }
}
