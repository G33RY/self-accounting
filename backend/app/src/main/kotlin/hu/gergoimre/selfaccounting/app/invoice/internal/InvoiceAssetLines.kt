package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetInvoiceLine
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.asset.api.AssetLines
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.invoice.api.ChainRole
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChains
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import org.springframework.stereotype.Component
import java.util.UUID

/** The invoice lines that name assets, for the asset register (it sits below invoice and reads them through [AssetLines]). */
@Component
class InvoiceAssetLines(
    private val repo: Invoices,
    private val lines: InvoiceLineRepository,
    private val chains: InvoiceChains,
) : AssetLines {
    override fun naming(assetIds: Collection<AssetId>): List<AssetInvoiceLine> {
        val named = lines.naming(assetIds)
        if (named.isEmpty()) return emptyList()
        val invoices = repo.findAll(named.map { it.first }.distinct()).associateBy { it.id }
        val live = live(invoices.values)
        return named
            .flatMap { (invoiceId, line) ->
                val invoice = checkNotNull(invoices[invoiceId]) { "a line's invoice is gone" }
                AssetLinkCarry.links(listOf(line)).map { (assetId, direction) ->
                    AssetInvoiceLine(
                        assetId = assetId,
                        direction = direction,
                        ref = AssetLineRef(invoiceId.value, line.lineNo),
                        invoiceNumber = invoice.invoiceNumber,
                        partnerName = if (invoice.direction == InvoiceDirection.INBOUND) invoice.supplierName else invoice.customerName,
                        description = line.description,
                        issueDate = invoice.issueDate,
                        live = invoiceId in live,
                    )
                }
            }.sortedWith(compareBy({ it.issueDate }, { it.invoiceNumber }, { it.ref.lineNo }))
    }

    override fun invoiceNumbers(invoiceIds: Collection<UUID>): Map<UUID, String?> =
        if (invoiceIds.isEmpty()) emptyMap() else repo.findAll(invoiceIds.map(::InvoiceId)).associate { it.id.value to it.invoiceNumber }

    /**
     * The invoices of [invoices] whose lines count for the asset register: not cancelled, and not reversed by a
     * confirmed storno (a storno still waiting for the owner leaves the original as it is).
     */
    private fun live(invoices: Collection<Invoice>): Set<InvoiceId> {
        val chainOf = chains.ofAll(invoices.toList())
        return invoices
            .filter { invoice ->
                val chain = chainOf[invoice.id]
                invoice.status != InvoiceStatus.CANCELLED &&
                    chain?.members.orEmpty().none { chain?.roleOf(it) == ChainRole.STORNO && it.status == InvoiceStatus.CONFIRMED }
            }.map { it.id }
            .toSet()
    }
}
