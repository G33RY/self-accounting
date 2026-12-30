package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.filing.api.AssetPurchase
import hu.gergoimre.selfaccounting.app.filing.api.AssetSaleLine
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAdjustmentKind
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAnswerState
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetQuestion
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetQuestionKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetAdjustment
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatLineKind
import hu.gergoimre.selfaccounting.core.vat.VatSchemeExits
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.YearMonth

/**
 * What a VAT period's capital asset questions (Áfa tv. 135–136. §) give its return: the questions, the blocking
 * issue of each one not yet answered, the owner's figures for row 35 and row 75, and what of them goes into the
 * return's inputs.
 */
data class CapitalAssetFindings(
    val questions: List<CapitalAssetQuestion>,
    val issues: List<Issue>,
    val payable: CapitalAssetAdjustment?,
    val extraDeduction: Money?,
    val hashInput: List<Map<String, Any?>>,
)

/**
 * The capital asset questions of a VAT period, in the two cases the owner chose on 2026-12-30: leaving the VAT
 * scheme (asked in the return with the last day under it) and selling an asset the owner marked, within its
 * adjustment period (asked in the sale's return). The app never computes the amount; it files the owner's answer.
 */
@Component
class CapitalAssetQuestions(
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val answers: CapitalAssetAnswerRepository,
) {
    /** The questions whose return is the one for [start]..[end], whose VAT lines are [lines]. */
    fun of(
        profile: TaxpayerProfile,
        start: LocalDate,
        end: LocalDate,
        lines: List<VatLine>,
    ): CapitalAssetFindings {
        val issues = mutableListOf<Issue>()
        val asked = mutableListOf<Pair<CapitalAssetAnswerKey, CapitalAssetQuestion>>()
        for (exit in VatSchemeExits.closingIn(profile, DateRange(start, end))) {
            val key = CapitalAssetAnswerKey.SchemeExit(exit)
            val stored = answers.find(key)
            asked += key to
                CapitalAssetQuestion(
                    CapitalAssetQuestionKind.SCHEME_EXIT,
                    exit,
                    exit.minusDays(1),
                    null,
                    exitPurchases(exit),
                    stored?.answer,
                    stored?.version ?: CapitalAssetAnswerState.NONE_RECORDED,
                )
            if (stored == null) {
                issues +=
                    issue(
                        "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED",
                        blocking = true,
                        "exitDate" to exit,
                        "lastDay" to exit.minusDays(1),
                        variant = "schemeExit",
                    )
            }
        }
        val supplies = lines.filter { it.kind == VatLineKind.SUPPLY }.associateBy { it.id }
        for (link in invoices.assetSales()) {
            val saleVat = supplies[lineId(link.saleInvoiceId.toString(), link.lineNo)] ?: continue
            val sale = checkNotNull(invoices.find(link.saleInvoiceId)) { "a VAT line's invoice is gone" }
            val purchase = checkNotNull(invoices.find(link.purchaseInvoiceId)) { "the sold asset's invoice is gone" }
            val marked = purchase.lines.filter { it.capitalAsset != null }
            val ref =
                listOf<Pair<String, Any?>>(
                    "number" to (sale.invoiceNumber ?: "–"),
                    "line" to link.lineNo,
                    "purchase" to (purchase.invoiceNumber ?: "–"),
                    "invoiceIds" to sale.id,
                )
            if (marked.isEmpty()) {
                issues += issue("CAPITAL_ASSET_SALE_NO_ASSET", blocking = true, ref)
                continue
            }
            val month = YearMonth.from(saleVat.taxPoint)
            val open = marked.filter { inAdjustmentPeriod(it, month) }
            if (open.isEmpty()) continue
            val key = CapitalAssetAnswerKey.AssetSale(sale.id, link.lineNo)
            val stored = answers.find(key)
            val saleLine = sale.lines.firstOrNull { it.lineNo == link.lineNo }
            asked += key to
                CapitalAssetQuestion(
                    CapitalAssetQuestionKind.ASSET_SALE,
                    null,
                    null,
                    AssetSaleLine(sale.id, sale.invoiceNumber, link.lineNo, saleLine?.description, saleVat.taxPoint),
                    purchases(purchase, open),
                    stored?.answer,
                    stored?.version ?: CapitalAssetAnswerState.NONE_RECORDED,
                )
            if (stored == null) issues += issue("CAPITAL_ASSET_ADJUSTMENT_UNANSWERED", blocking = true, ref, variant = "assetSale")
        }
        val answered = asked.mapNotNull { it.second.answer }
        val payable = answered.filter { it.adjustment == CapitalAssetAdjustmentKind.PAYABLE }
        val extra = answered.filter { it.adjustment == CapitalAssetAdjustmentKind.EXTRA_DEDUCTION }
        return CapitalAssetFindings(
            asked.map { it.second },
            issues,
            payable.takeIf { it.isNotEmpty() }?.let { answers ->
                CapitalAssetAdjustment(
                    answers.map { checkNotNull(it.baseHuf) { "a payable answer without a base" } }.sum(Forint.HUF),
                    answers.map { checkNotNull(it.taxHuf) { "a payable answer without a tax" } }.sum(Forint.HUF),
                )
            },
            extra.takeIf { it.isNotEmpty() }?.map { checkNotNull(it.taxHuf) { "an extra deduction without a tax" } }?.sum(Forint.HUF),
            asked.map { (key, question) -> mapOf("question" to key.details(), "answer" to question.answer) },
        )
    }

    /**
     * The purchases leaving the VAT scheme on [exit] can adjust: each marked asset still inside its adjustment
     * period, then every other purchase that deducted VAT in the [CapitalAssetKind.ASSET] period before [exit],
     * newest first, for the owner to tell which of them is an asset.
     */
    private fun exitPurchases(exit: LocalDate): List<AssetPurchase> {
        val month = YearMonth.from(exit)
        val marked =
            invoices
                .withCapitalAssets()
                .filter { it.status != InvoiceStatus.CANCELLED }
                .flatMap { invoice -> purchases(invoice, invoice.lines.filter { inAdjustmentPeriod(it, month) }) }
        val recent = inputs.vatLines(exit.minusMonths(CapitalAssetKind.ASSET.adjustmentMonths), exit.minusDays(1))
        val lineOf =
            invoices
                .findAll(recent.invoiceIds)
                .flatMap { invoice -> invoice.lines.map { lineId(invoice.id.toString(), it.lineNo) to (invoice to it) } }
                .toMap()
        val shown = marked.map { it.invoiceId to it.lineNo }.toSet()
        val others =
            recent.lines
                .mapNotNull { vat ->
                    val deducted = vat.deductibleTax()?.takeIf { it.isPositive } ?: return@mapNotNull null
                    val (invoice, line) = lineOf[vat.id] ?: return@mapNotNull null
                    purchase(invoice, line, vat.taxPoint, deducted)
                }.filter { (it.invoiceId to it.lineNo) !in shown }
                .sortedByDescending { it.taxPoint }
        return marked + others
    }

    /** [lines] of [invoice], with the VAT each deducted in its own return. */
    private fun purchases(
        invoice: Invoice,
        lines: List<InvoiceLine>,
    ): List<AssetPurchase> {
        if (lines.isEmpty()) return emptyList()
        val vat = inputs.original(invoice).lines.associateBy { it.id }
        return lines.map { line ->
            val own = vat[lineId(invoice.id.toString(), line.lineNo)]
            purchase(invoice, line, own?.taxPoint, own?.deductibleTax() ?: Forint.ZERO)
        }
    }

    private fun purchase(
        invoice: Invoice,
        line: InvoiceLine,
        taxPoint: LocalDate?,
        deducted: Money,
    ) = AssetPurchase(
        invoice.id,
        invoice.invoiceNumber,
        invoice.supplierName,
        line.lineNo,
        line.description,
        taxPoint,
        line.capitalAsset,
        line.capitalAssetInUseFrom,
        deducted,
    )

    private fun inAdjustmentPeriod(
        line: InvoiceLine,
        month: YearMonth,
    ): Boolean {
        val kind = line.capitalAsset ?: return false
        val inUseFrom = checkNotNull(line.capitalAssetInUseFrom) { "a marked asset without its month of first use" }
        return kind.inAdjustmentPeriod(inUseFrom, month)
    }

    /** The id the VAT line of an invoice line has ([FilingInputs.factsId], then the line number). */
    private fun lineId(
        invoiceId: String,
        lineNo: Int,
    ) = "invoice:$invoiceId/$lineNo"
}
