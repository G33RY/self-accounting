package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetError
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkWriter
import hu.gergoimre.selfaccounting.app.asset.api.AssetRecords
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
    /** Refuses the links of [after] the rules do not allow; [before] is the invoice as stored, whose links stand. */
    fun check(
        before: Invoice,
        after: Invoice,
    ) {
        for (line in after.lines) {
            val no = "line" to line.lineNo
            when {
                line.notAsset && (line.assetId != null || line.soldAssetId != null) -> throw AssetError.LINE_NOT_ASSET.exception(no)
                line.assetId != null && line.soldAssetId != null -> throw AssetError.LINE_TAKEN.exception(no)
                line.assetId != null && after.direction != InvoiceDirection.INBOUND -> throw AssetError.PURCHASE_LINE_ONLY.exception(no)
                line.soldAssetId != null && after.direction != InvoiceDirection.OUTBOUND -> throw AssetError.SALE_LINE_ONLY.exception(no)
            }
        }
        after.lines
            .filter { it.soldAssetId != null }
            .groupBy { it.soldAssetId }
            .values
            .firstOrNull { it.size > 1 }
            ?.let { throw AssetError.ALREADY_SOLD.exception("line" to it.last().lineNo) }
        val added = AssetLinkCarry.links(after.lines) - AssetLinkCarry.links(before.lines)
        if (added.isEmpty()) return
        val ids = added.map { it.first }.toSet()
        val known = records.findAll(ids).map { it.id }.toSet()
        val soldElsewhere =
            assetLines
                .naming(ids)
                .filter { it.direction == AssetLinkDirection.SALE && it.live && it.ref.invoiceId != after.id.value }
                .map { it.assetId }
                .toSet()
        for ((assetId, direction) in added) {
            val no = "line" to lineNaming(after.lines, assetId, direction)
            if (assetId !in known) throw AssetError.UNKNOWN.exception(no)
            if (assetId in soldElsewhere) throw AssetError.ALREADY_SOLD.exception(no)
        }
    }

    /** The owner linked lines of [after] again: the links a NAV re-read lost on it are settled. */
    fun settled(
        before: List<InvoiceLine>,
        after: Invoice,
    ) {
        (AssetLinkCarry.links(after.lines) - AssetLinkCarry.links(before)).forEach { (assetId, _) ->
            records.relinked(assetId, after.id.value)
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

/** Writes asset links on single invoice lines for the asset library, by the rules of [InvoiceAssetLinks]. */
@Component
class InvoiceAssetLinkWriter(
    private val repo: Invoices,
    private val rules: InvoiceAssetLinks,
    private val followUps: InvoiceChangeFollowUps,
) : AssetLinkWriter {
    override fun link(
        assetId: AssetId,
        ref: AssetLineRef,
        direction: AssetLinkDirection,
    ) {
        val (invoice, line) = locked(ref)
        val no = "line" to line.lineNo
        if (line.notAsset) throw AssetError.LINE_NOT_ASSET.exception(no)
        if (line.assetId != null || line.soldAssetId != null) throw AssetError.LINE_TAKEN.exception(no)
        val linked =
            if (direction == AssetLinkDirection.PURCHASE) line.copy(assetId = assetId) else line.copy(soldAssetId = assetId)
        val updated = invoice.copy(lines = invoice.lines.map { if (it.lineNo == line.lineNo) linked else it })
        rules.check(invoice, updated)
        // The lines differ, so the version moves on: a page opened before cannot write the link away.
        repo.save(updated, withLines = true)
        rules.settled(invoice.lines, updated)
    }

    override fun unlink(
        assetId: AssetId,
        ref: AssetLineRef,
    ) {
        val (invoice, line) = locked(ref)
        if (line.assetId != assetId && line.soldAssetId != assetId) throw AssetError.LINE_NOT_LINKED.exception("line" to line.lineNo)
        val unlinked =
            line.copy(
                assetId = line.assetId.takeIf { it != assetId },
                soldAssetId = line.soldAssetId.takeIf { it != assetId },
            )
        repo.save(invoice.copy(lines = invoice.lines.map { if (it.lineNo == line.lineNo) unlinked else it }), withLines = true)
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
