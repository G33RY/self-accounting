package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetError
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLineAssetMark
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceUpdate
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * The owner's asset mark on one invoice line, set on the invoice page: the asset a sale line sells, or that a line is
 * no asset. It changes only that line's mark, never the invoice's classification or its other lines, and says so in
 * the invoice's history and the asset's.
 */
@Component
class InvoiceAssetMarks(
    private val repo: Invoices,
    private val rules: InvoiceAssetLinks,
    private val followUps: InvoiceChangeFollowUps,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    /**
     * Sets line [lineNo]'s mark to [mark], only while the invoice is at the version the owner saw. The mark it already
     * has writes nothing and keeps the version.
     */
    fun mark(
        id: InvoiceId,
        lineNo: Int,
        mark: InvoiceLineAssetMark,
        actor: String,
        ifMatch: IfMatch,
    ): InvoiceUpdate {
        val changed = tx.execute { marked(id, lineNo, mark, actor, ifMatch) } == true
        val impact = if (changed) followUps.afterChange(id, actor) else emptyList()
        return InvoiceUpdate(repo.existing(id), impact)
    }

    /** Writes the mark in the caller's transaction, holding the invoice from the read to the save; false when it is the same. */
    private fun marked(
        id: InvoiceId,
        lineNo: Int,
        mark: InvoiceLineAssetMark,
        actor: String,
        ifMatch: IfMatch,
    ): Boolean {
        val invoice = repo.lockedExisting(id)
        ifMatch.check(invoice.version)
        val line =
            invoice.lines.firstOrNull { it.lineNo == lineNo }
                ?: throw AssetError.LINE_NOT_FOUND.exception("invoiceId" to id.value, "line" to lineNo)
        val marked = line.copy(soldAssetId = mark.soldAssetId?.let(::AssetId), notAsset = mark.notAsset)
        if (marked == line) return false
        val updated = invoice.copy(lines = invoice.lines.map { if (it.lineNo == lineNo) marked else it })
        rules.applied(invoice, updated)
        repo.save(updated, withLines = true)
        val notAsset =
            if (marked.notAsset !=
                line.notAsset
            ) {
                listOf(InvoiceAssetHistory.notAsset(id, lineNo, marked.notAsset))
            } else {
                emptyList()
            }
        (notAsset + rules.history(invoice, updated)).forEach { it.record(audit, actor) }
        return true
    }
}
