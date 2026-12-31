package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.vat.VatLine

/** A purchase storno's VAT lines in its original's period, with the original's row 77 part, or why they have none. */
data class AssetStornoVat(
    val lines: List<VatLine>,
    val issues: List<Issue>,
)

/**
 * A purchase storno netted in its original's own period ([StornoVat.OwnLines]) takes the VAT of the original's
 * asset lines off row 77 too (2665 kitöltési útmutató, 77. sor: the row 76 VAT of tárgyi eszköz purchases). A line
 * of the storno reverses an asset line when it has the same number and rate and the negated net amount; when a
 * storno does not reverse each asset line so, the return waits for the owner (ASSET_CHAIN_UNMAPPED). A storno in a
 * later period adds the deducted VAT back on row 31 ([PurchaseStornoVat]), which leaves row 77 alone.
 */
object AssetStornoLines {
    /** [own], the storno's VAT lines, each reversing an asset line of [base] marked for row 77; [vatLineId] names a line's VAT line. */
    fun of(
        storno: Invoice,
        base: Invoice?,
        own: List<VatLine>,
        vatLineId: (Int) -> String,
    ): AssetStornoVat {
        val assetLines = base?.lines.orEmpty().filter { it.assetId != null }
        if (assetLines.isEmpty()) return AssetStornoVat(own, emptyList())
        val stornoLines = storno.lines.associateBy { it.lineNo }
        val reversing = assetLines.mapNotNull { original -> stornoLines[original.lineNo]?.takeIf { reverses(it, original) } }
        if (reversing.size != assetLines.size) {
            val ref =
                listOf(
                    "invoiceId" to storno.id,
                    "invoiceIds" to storno.id,
                    "number" to (storno.invoiceNumber ?: "–"),
                    "baseNumber" to (base?.invoiceNumber ?: "–"),
                )
            return AssetStornoVat(own, listOf(issue("ASSET_CHAIN_UNMAPPED", blocking = true, ref)))
        }
        val ids = reversing.map { vatLineId(it.lineNo) }.toSet()
        return AssetStornoVat(own.map { if (it.id in ids) it.copy(capitalAsset = true) else it }, emptyList())
    }

    private fun reverses(
        storno: InvoiceLine,
        original: InvoiceLine,
    ): Boolean {
        val net = storno.netAmount ?: return false
        val originalNet = original.netAmount ?: return false
        val sameRate =
            if (storno.vatRate == null || original.vatRate == null) {
                storno.vatRate == original.vatRate
            } else {
                storno.vatRate.compareTo(original.vatRate) == 0
            }
        return sameRate && net.compareTo(originalNet.negate()) == 0
    }
}
