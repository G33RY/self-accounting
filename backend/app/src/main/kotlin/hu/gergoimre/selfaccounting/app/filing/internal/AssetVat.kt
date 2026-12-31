package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.asset.api.AssetDeduction
import hu.gergoimre.selfaccounting.app.asset.api.AssetDeductions
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.vat.VatLineKind
import org.springframework.stereotype.Component
import java.time.LocalDate

/** What an asset line deducted, and the tax point its own return deducted it at. */
data class AssetLineVat(
    val deduction: AssetDeduction,
    val taxPoint: LocalDate?,
)

/**
 * The VAT the asset register's purchase lines deducted, each as its own return counts it. While something blocks
 * that return from counting the invoice, the VAT is not known: it is null with the blocking issue's code, never 0.
 */
@Component
class AssetVat(
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val answers: CapitalAssetAnswerRepository,
) : AssetDeductions {
    override fun of(lines: Collection<AssetLineRef>): Map<AssetLineRef, AssetDeduction> = lines(lines).mapValues { it.value.deduction }

    /** What each of [refs] deducted, with the tax point its return deducted it at (null while no return counts it). */
    fun lines(refs: Collection<AssetLineRef>): Map<AssetLineRef, AssetLineVat> {
        if (refs.isEmpty()) return emptyMap()
        val vat = inputs.original(invoices.findAll(refs.map { InvoiceId(it.invoiceId) }.distinct()))
        return refs.associateWith { ref ->
            val id = InvoiceId(ref.invoiceId)
            val own = vat[id] ?: return@associateWith AssetLineVat(AssetDeduction(null, INVOICE_MISSING), null)
            val line = own.lines.firstOrNull { it.id == inputs.vatLineId(id, ref.lineNo) && it.kind == VatLineKind.SUPPLY }
            val blocking = own.issues.firstOrNull { it.blocking }
            if (blocking != null) {
                AssetLineVat(AssetDeduction(null, blocking.code), null)
            } else {
                AssetLineVat(AssetDeduction(line?.deductibleTax() ?: Forint.ZERO, null), line?.taxPoint)
            }
        }
    }

    override fun saleAnswered(assetId: AssetId): Boolean = answers.answeredSale(assetId)

    private companion object {
        const val INVOICE_MISSING = "INVOICE_MISSING"
    }
}
