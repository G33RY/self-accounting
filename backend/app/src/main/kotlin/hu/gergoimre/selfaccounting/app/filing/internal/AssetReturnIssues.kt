package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetRecords
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.VatInputs
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import org.springframework.stereotype.Component

/**
 * What the asset register means for a VAT return beyond its rows: a link a NAV re-read lost on one of its invoices
 * blocks it until the owner settles it (ASSET_LINK_LOST), and a goods purchase that deducted VAT, with no asset and
 * no "not an asset" mark, warns that row 77 may be incomplete (ASSET_UNDECIDED_GOODS; the owner's decision of
 * 2026-12-31: "Non-blocking warning").
 */
@Component
class AssetReturnIssues(
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val records: AssetRecords,
) {
    fun of(vat: VatInputs): List<Issue> {
        val inPeriod = vat.invoiceIds.toSet()
        if (inPeriod.isEmpty()) return emptyList()
        val byId = invoices.findAll(inPeriod).associateBy { it.id }
        val lost =
            records.lostLinks().mapNotNull { link ->
                val invoice = byId[InvoiceId(link.invoiceId)] ?: return@mapNotNull null
                issue(
                    "ASSET_LINK_LOST",
                    blocking = true,
                    "invoiceId" to invoice.id,
                    "invoiceIds" to invoice.id,
                    "number" to (invoice.invoiceNumber ?: "–"),
                    "assetId" to link.assetId,
                )
            }
        val deducting =
            vat.lines
                .filter { it.deductibleTax()?.isPositive == true }
                .map { it.id }
                .toSet()
        val undecided =
            byId.values
                .filter { it.direction == InvoiceDirection.INBOUND }
                .mapNotNull { invoice ->
                    val lines =
                        invoice.lines.filter {
                            it.supplyKind == SupplyKind.GOODS && it.assetId == null && !it.notAsset &&
                                inputs.vatLineId(invoice.id, it.lineNo) in deducting
                        }
                    if (lines.isEmpty()) return@mapNotNull null
                    issue(
                        "ASSET_UNDECIDED_GOODS",
                        blocking = false,
                        "invoiceId" to invoice.id,
                        "invoiceIds" to invoice.id,
                        "number" to (invoice.invoiceNumber ?: "–"),
                        "lines" to lines.joinToString { it.lineNo.toString() },
                    )
                }
        return lost + undecided
    }
}
