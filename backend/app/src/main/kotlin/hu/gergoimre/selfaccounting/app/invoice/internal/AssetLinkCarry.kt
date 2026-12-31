package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine

/**
 * What a source's new lines (NAV's report, a new reading) keep of the owner's asset links and "no asset" marks:
 * a line keeps them when the new lines have one with the same figures, whatever the invoice's status. A link
 * with no such line is lost, and the asset waits for the owner ([InvoiceAssetLinks.recordLost]).
 */
object AssetLinkCarry {
    /** [after] with the links and marks of the [before] lines of the same figures. */
    fun carried(
        before: List<InvoiceLine>,
        after: List<InvoiceLine>,
    ): List<InvoiceLine> {
        val unmatched = before.filter { it.assetId != null || it.soldAssetId != null || it.notAsset }.toMutableList()
        return after.map { line ->
            val same = unmatched.firstOrNull { InvoiceFields.sameFigures(it, line) } ?: return@map line
            unmatched.remove(same)
            line.copy(assetId = same.assetId, soldAssetId = same.soldAssetId, notAsset = same.notAsset)
        }
    }

    /** The links of [before] that no line of [after] has. */
    fun lost(
        before: List<InvoiceLine>,
        after: List<InvoiceLine>,
    ): Set<Pair<AssetId, AssetLinkDirection>> = links(before) - links(after)

    /** The links of [lines]: each asset a line names, with the side it names it on. */
    fun links(lines: List<InvoiceLine>): Set<Pair<AssetId, AssetLinkDirection>> =
        lines
            .flatMap { line ->
                listOfNotNull(
                    line.assetId?.let { it to AssetLinkDirection.PURCHASE },
                    line.soldAssetId?.let { it to AssetLinkDirection.SALE },
                )
            }.toSet()
}
