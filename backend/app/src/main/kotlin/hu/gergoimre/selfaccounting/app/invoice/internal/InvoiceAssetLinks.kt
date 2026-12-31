package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetError
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkWriter
import hu.gergoimre.selfaccounting.app.asset.api.AssetRecords
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.exception
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * The one owner of what an invoice line may say about the asset register: a purchase line names the asset it
 * bought or upgraded, a sale line the asset it sells, and a line the owner said is no asset names none. An asset
 * is sold by one live sale line at most, and a sold asset takes no further purchase line.
 */
@Component
class InvoiceAssetLinks(
    private val records: AssetRecords,
    private val assetLines: InvoiceAssetLines,
) {
    /**
     * Refuses the links of [after] the rules do not allow, and settles the links a NAV re-read lost that [after]
     * links again. [before] is the invoice as stored, whose links stand. Run in the transaction that saves [after].
     */
    fun applied(
        before: Invoice,
        after: Invoice,
    ) {
        check(before, after)
        (AssetLinkCarry.links(after.lines) - AssetLinkCarry.links(before.lines)).forEach { (assetId, _) ->
            records.relinked(assetId, after.id.value)
        }
    }

    /** The history entries, on the invoice and on each asset, of the owner changing [before]'s links to [after]'s. */
    fun history(
        before: Invoice,
        after: Invoice,
    ): List<AssetLinkEntry> {
        val ids = (AssetLinkCarry.links(before.lines) + AssetLinkCarry.links(after.lines)).map { it.first }.toSet()
        if (ids.isEmpty()) return emptyList()
        return InvoiceAssetHistory.changed(after.id, before.lines, after.lines, names(ids))
    }

    /** The name of each of [ids] that exists. */
    fun names(ids: Set<AssetId>): Map<AssetId, String> = records.findAll(ids).associate { it.id to it.name }

    private fun check(
        before: Invoice,
        after: Invoice,
    ) {
        val refused = after.lines.firstNotNullOfOrNull { refusal(it, after.direction) } ?: soldTwice(after) ?: unknownOrSold(before, after)
        refused?.let { (error, lineNo) -> throw error.exception("line" to lineNo) }
    }

    /** What a line's links break on their own: "not an asset" with a link, both links, or a link on the wrong side. */
    private fun refusal(
        line: InvoiceLine,
        direction: InvoiceDirection,
    ): Pair<AssetError, Int>? {
        val error =
            when {
                line.notAsset && (line.assetId != null || line.soldAssetId != null) -> AssetError.LINE_NOT_ASSET
                line.assetId != null && line.soldAssetId != null -> AssetError.LINE_TAKEN
                line.assetId != null && direction != InvoiceDirection.INBOUND -> AssetError.PURCHASE_LINE_ONLY
                line.soldAssetId != null && direction != InvoiceDirection.OUTBOUND -> AssetError.SALE_LINE_ONLY
                else -> null
            }
        return error?.let { it to line.lineNo }
    }

    /** Two lines of one sale selling the same asset. */
    private fun soldTwice(invoice: Invoice): Pair<AssetError, Int>? =
        invoice.lines
            .filter { it.soldAssetId != null }
            .groupBy { it.soldAssetId }
            .values
            .firstOrNull { it.size > 1 }
            ?.let { AssetError.ALREADY_SOLD to it.last().lineNo }

    /** A new link naming an asset that does not exist, or one another live sale already sells. */
    private fun unknownOrSold(
        before: Invoice,
        after: Invoice,
    ): Pair<AssetError, Int>? {
        val added = AssetLinkCarry.links(after.lines) - AssetLinkCarry.links(before.lines)
        if (added.isEmpty()) return null
        val ids = added.map { it.first }.toSet()
        val known = records.findAll(ids).map { it.id }.toSet()
        val soldElsewhere =
            assetLines
                .naming(ids)
                .filter { it.direction == AssetLinkDirection.SALE && it.live && it.ref.invoiceId != after.id.value }
                .map { it.assetId }
                .toSet()
        return added.firstNotNullOfOrNull { (assetId, direction) ->
            val error =
                when (assetId) {
                    !in known -> AssetError.UNKNOWN
                    in soldElsewhere -> AssetError.ALREADY_SOLD
                    else -> null
                }
            error?.let { it to lineNaming(after.lines, assetId, direction) }
        }
    }

    /** A source's new lines of [invoiceId] replaced [before] with [after]: each link they lost waits for the owner. */
    fun recordLost(
        invoiceId: InvoiceId,
        before: List<InvoiceLine>,
        after: List<InvoiceLine>,
    ) {
        AssetLinkCarry.lost(before, after).forEach { (assetId, direction) -> records.recordLost(assetId, invoiceId.value, direction) }
    }

    private fun lineNaming(
        lines: List<InvoiceLine>,
        assetId: AssetId,
        direction: AssetLinkDirection,
    ): Int =
        lines
            .first { (if (direction == AssetLinkDirection.PURCHASE) it.assetId else it.soldAssetId) == assetId }
            .lineNo
}

/**
 * Writes asset links on single invoice lines for the asset library, by the rules of [InvoiceAssetLinks]. The asset
 * library writes the asset's history entry; this writes the invoice's.
 */
@Component
class InvoiceAssetLinkWriter(
    private val repo: Invoices,
    private val rules: InvoiceAssetLinks,
    private val followUps: InvoiceChangeFollowUps,
    private val audit: AuditLog,
) : AssetLinkWriter {
    override fun link(
        assetId: AssetId,
        ref: AssetLineRef,
        direction: AssetLinkDirection,
        actor: String,
    ) {
        val (invoice, line) = locked(ref)
        val no = "line" to line.lineNo
        if (line.notAsset) throw AssetError.LINE_NOT_ASSET.exception(no)
        if (line.assetId != null || line.soldAssetId != null) throw AssetError.LINE_TAKEN.exception(no)
        val linked =
            if (direction == AssetLinkDirection.PURCHASE) line.copy(assetId = assetId) else line.copy(soldAssetId = assetId)
        val updated = invoice.copy(lines = invoice.lines.map { if (it.lineNo == line.lineNo) linked else it })
        rules.applied(invoice, updated)
        // The lines differ, so the version moves on: a page opened before cannot write the link away.
        repo.save(updated, withLines = true)
        recordOnInvoice(invoice, line.lineNo, assetId, direction, linked = true, actor)
    }

    /** Takes [assetId] off line [ref], on whichever side the line names it. */
    override fun unlink(
        assetId: AssetId,
        ref: AssetLineRef,
        actor: String,
    ) {
        val (invoice, line) = locked(ref)
        val direction =
            when (assetId) {
                line.assetId -> AssetLinkDirection.PURCHASE
                line.soldAssetId -> AssetLinkDirection.SALE
                else -> throw AssetError.LINE_NOT_LINKED.exception("line" to line.lineNo)
            }
        val unlinked =
            line.copy(
                assetId = line.assetId.takeIf { it != assetId },
                soldAssetId = line.soldAssetId.takeIf { it != assetId },
            )
        repo.save(invoice.copy(lines = invoice.lines.map { if (it.lineNo == line.lineNo) unlinked else it }), withLines = true)
        recordOnInvoice(invoice, line.lineNo, assetId, direction, linked = false, actor)
    }

    private fun recordOnInvoice(
        invoice: Invoice,
        lineNo: Int,
        assetId: AssetId,
        direction: AssetLinkDirection,
        linked: Boolean,
        actor: String,
    ) {
        val name = rules.names(setOf(assetId))[assetId]
        InvoiceAssetHistory.onInvoice(invoice.id, lineNo, assetId, name, direction, linked).record(audit, actor)
    }

    override fun changed(
        invoiceIds: Collection<UUID>,
        actor: String,
    ) {
        invoiceIds.forEach { followUps.afterChange(InvoiceId(it), actor) }
    }

    private fun locked(ref: AssetLineRef): Pair<Invoice, InvoiceLine> {
        val notFound = { AssetError.LINE_NOT_FOUND.exception("invoiceId" to ref.invoiceId, "line" to ref.lineNo) }
        val invoice = repo.lock(InvoiceId(ref.invoiceId)) ?: throw notFound()
        val line = invoice.lines.firstOrNull { it.lineNo == ref.lineNo } ?: throw notFound()
        return invoice to line
    }
}
