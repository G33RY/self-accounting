package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.selfaccounting.app.asset.api.ASSET_AUDIT_SUBJECT
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine

/** One history entry about the asset links of invoice lines: on the invoice, or on the asset. */
data class AssetLinkEntry(
    val action: AuditAction,
    val subjectType: String,
    val subjectId: Identifier,
    val details: Map<String, Any?>,
) {
    fun record(
        audit: AuditLog,
        actor: String,
    ) = audit.record(actor, action, subjectType, subjectId, details)
}

/**
 * Words the asset-link changes of an invoice's lines as history entries. The invoice's entry names the line and the
 * asset, keeping the asset's name for after it is deleted (the owner's decision of 2026-12-31: "Keep the asset's
 * name"); the asset's entry names the invoice and the line.
 */
object InvoiceAssetHistory {
    /** The invoice's entry: line [lineNo] of it now names [assetId] as [direction] ([linked]), or no longer does. */
    fun onInvoice(
        invoiceId: InvoiceId,
        lineNo: Int,
        assetId: AssetId,
        assetName: String?,
        direction: AssetLinkDirection,
        linked: Boolean,
    ) = AssetLinkEntry(
        invoiceAction(direction, linked),
        INVOICE_SUBJECT,
        invoiceId,
        mapOf("line" to lineNo, "assetId" to assetId.value, "assetName" to assetName),
    )

    /** The invoice's entry: the owner marked line [lineNo] as no asset ([marked]), or took the mark off. */
    fun notAsset(
        invoiceId: InvoiceId,
        lineNo: Int,
        marked: Boolean,
    ) = AssetLinkEntry(
        if (marked) AuditAction.INVOICE_LINE_NOT_ASSET else AuditAction.INVOICE_LINE_NOT_ASSET_UNDONE,
        INVOICE_SUBJECT,
        invoiceId,
        mapOf("line" to lineNo),
    )

    /**
     * Both sides' entries of the links [before] had and [after] has. Links are counted per asset and side, not by
     * line number: renumbered lines are no change, and dropping one of two lines of the same asset is one.
     */
    fun changed(
        invoiceId: InvoiceId,
        before: List<InvoiceLine>,
        after: List<InvoiceLine>,
        names: Map<AssetId, String>,
    ): List<AssetLinkEntry> {
        val old = linesByLink(before)
        val new = linesByLink(after)
        return (old.keys + new.keys).flatMap { link ->
            val was = old[link].orEmpty()
            val now = new[link].orEmpty()
            val added = pick(now, was, now.size - was.size).map { it to true }
            val removed = pick(was, now, was.size - now.size).map { it to false }
            (removed + added).flatMap { (lineNo, linked) ->
                val (assetId, direction) = link
                listOf(
                    onInvoice(invoiceId, lineNo, assetId, names[assetId], direction, linked),
                    AssetLinkEntry(
                        assetAction(direction, linked),
                        ASSET_AUDIT_SUBJECT,
                        assetId,
                        mapOf("invoiceId" to invoiceId.value, "line" to lineNo),
                    ),
                )
            }
        }
    }

    /** The numbers of the lines naming each asset, by side. */
    private fun linesByLink(lines: List<InvoiceLine>): Map<Pair<AssetId, AssetLinkDirection>, List<Int>> =
        lines
            .flatMap { line ->
                listOfNotNull(
                    line.assetId?.let { Triple(it, AssetLinkDirection.PURCHASE, line.lineNo) },
                    line.soldAssetId?.let { Triple(it, AssetLinkDirection.SALE, line.lineNo) },
                )
            }.groupBy({ (assetId, direction, _) -> assetId to direction }, { it.third })

    /** [count] of the line numbers in [from], those not in [other] first: the lines that came or went. */
    private fun pick(
        from: List<Int>,
        other: List<Int>,
        count: Int,
    ): List<Int> = if (count <= 0) emptyList() else (from.filterNot { it in other } + from.filter { it in other }).take(count)

    private fun invoiceAction(
        direction: AssetLinkDirection,
        linked: Boolean,
    ): AuditAction =
        when (direction) {
            AssetLinkDirection.PURCHASE -> if (linked) AuditAction.INVOICE_LINE_IN_ASSET else AuditAction.INVOICE_LINE_OUT_OF_ASSET
            AssetLinkDirection.SALE -> if (linked) AuditAction.INVOICE_LINE_SELLS_ASSET else AuditAction.INVOICE_LINE_SALE_UNLINKED
        }

    private fun assetAction(
        direction: AssetLinkDirection,
        linked: Boolean,
    ): AuditAction =
        when (direction) {
            AssetLinkDirection.PURCHASE -> if (linked) AuditAction.ASSET_LINE_ADDED else AuditAction.ASSET_LINE_REMOVED
            AssetLinkDirection.SALE -> if (linked) AuditAction.ASSET_SOLD else AuditAction.ASSET_SALE_UNLINKED
        }

    private const val INVOICE_SUBJECT = "invoice"
}
