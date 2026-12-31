package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.asset.api.Asset
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetInvoiceLine
import hu.gergoimre.selfaccounting.app.asset.api.AssetLines
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.asset.api.AssetRecords
import hu.gergoimre.selfaccounting.app.filing.api.AssetPurchase
import hu.gergoimre.selfaccounting.app.filing.api.AssetSaleLine
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAdjustmentKind
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAnswerState
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetQuestion
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetQuestionKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.QuestionAsset
import hu.gergoimre.selfaccounting.app.filing.api.VatInputs
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.contentKey
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetAdjustment
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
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

/** A question as it stands now, and the hash of what it shows: an answer counts only for the question it answered. */
data class AskedQuestion(
    val key: CapitalAssetAnswerKey,
    val question: CapitalAssetQuestion,
    val hash: String,
)

/**
 * The capital asset questions of a VAT period, in the two cases the owner chose on 2026-12-30: leaving the VAT
 * scheme (asked in the return with the last day under it) and selling an asset of the asset library within its
 * adjustment period (asked in the sale's return). The app never computes the amount; it files the owner's answer.
 */
@Component
class CapitalAssetQuestions(
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val answers: CapitalAssetAnswerRepository,
    private val assets: AssetRecords,
    private val assetLines: AssetLines,
    private val assetVat: AssetVat,
    private val returnIssues: AssetReturnIssues,
    private val json: Json,
) {
    /**
     * The questions whose return is the one for [start]..[end], whose VAT inputs are [vat], with the asset register's
     * other issues for that return ([AssetReturnIssues]).
     */
    fun of(
        profile: TaxpayerProfile,
        start: LocalDate,
        end: LocalDate,
        vat: VatInputs,
    ): CapitalAssetFindings {
        val register = register()
        val issues = mutableListOf<Issue>()
        val asked = mutableListOf<AskedQuestion>()
        for (exit in VatSchemeExits.closingIn(profile, DateRange(start, end))) {
            val question = schemeExit(exit, register)
            asked += question
            if (question.question.answer == null) {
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
        val supplies = vat.lines.filter { it.kind == VatLineKind.SUPPLY }.associateBy { it.id }
        val sales =
            register.liveSales.mapNotNull { sale ->
                val saleVat = supplies[inputs.vatLineId(InvoiceId(sale.ref.invoiceId), sale.ref.lineNo)]
                saleVat?.let { sale(sale, it.taxPoint, register) }?.let { sale to it }
            }
        for ((sale, question) in sales) {
            asked += question
            if (question.question.answer == null) {
                val ref =
                    listOf<Pair<String, Any?>>(
                        "number" to (sale.invoiceNumber ?: "–"),
                        "line" to sale.ref.lineNo,
                        "asset" to question.question.asset?.name,
                        "invoiceIds" to InvoiceId(sale.ref.invoiceId),
                    )
                issues += issue("CAPITAL_ASSET_ADJUSTMENT_UNANSWERED", blocking = true, ref, variant = "assetSale")
            }
        }
        val answered = asked.mapNotNull { it.question.answer }
        val payable = answered.filter { it.adjustment == CapitalAssetAdjustmentKind.PAYABLE }
        val extra = answered.filter { it.adjustment == CapitalAssetAdjustmentKind.EXTRA_DEDUCTION }
        return CapitalAssetFindings(
            asked.map { it.question },
            issues + returnIssues.of(vat),
            payable.takeIf { it.isNotEmpty() }?.let { answers ->
                CapitalAssetAdjustment(
                    answers.map { checkNotNull(it.baseHuf) { "a payable answer without a base" } }.sum(Forint.HUF),
                    answers.map { checkNotNull(it.taxHuf) { "a payable answer without a tax" } }.sum(Forint.HUF),
                )
            },
            extra.takeIf { it.isNotEmpty() }?.map { checkNotNull(it.taxHuf) { "an extra deduction without a tax" } }?.sum(Forint.HUF),
            asked.map { mapOf("question" to it.key.details(), "answer" to it.question.answer) },
        )
    }

    /** The question of [key] as it stands now, for answering it; null when there is no such question. */
    fun asked(
        profile: TaxpayerProfile,
        key: CapitalAssetAnswerKey,
    ): AskedQuestion? {
        val register = register()
        return when (key) {
            is CapitalAssetAnswerKey.SchemeExit -> {
                if (key.exitDate in VatSchemeExits.of(profile)) schemeExit(key.exitDate, register) else null
            }

            is CapitalAssetAnswerKey.AssetSale -> {
                val sale =
                    register.liveSales.firstOrNull { it.assetId == key.assetId && it.ref.invoiceId == key.saleInvoiceId.value }
                        ?: return null
                val invoice = invoices.find(key.saleInvoiceId) ?: return null
                val vatLineId = inputs.vatLineId(invoice.id, sale.ref.lineNo)
                val taxPoint =
                    inputs
                        .original(invoice)
                        .lines
                        .firstOrNull { it.id == vatLineId && it.kind == VatLineKind.SUPPLY }
                        ?.taxPoint
                        ?: return null
                sale(sale, taxPoint, register)
            }
        }
    }

    /** The asset library as the questions read it: the assets, oldest in use first, and the lines that name them. */
    private class Register(
        val assets: Map<AssetId, Asset>,
        val lines: List<AssetInvoiceLine>,
    ) {
        val liveSales = lines.filter { it.direction == AssetLinkDirection.SALE && it.live }
        val sold = liveSales.map { it.assetId }.toSet()

        fun purchasesOf(id: AssetId) = lines.filter { it.assetId == id && it.direction == AssetLinkDirection.PURCHASE && it.live }
    }

    private fun register(): Register {
        val all = assets.all()
        return Register(all.associateBy { it.id }, assetLines.naming(all.map { it.id }))
    }

    /**
     * Leaving the VAT scheme on [exit]: each asset still in use and inside its adjustment period, then every other
     * purchase in no asset that deducted VAT in the [CapitalAssetKind.ASSET] period before [exit], newest first, for
     * the owner to tell which of them is an asset.
     */
    private fun schemeExit(
        exit: LocalDate,
        register: Register,
    ): AskedQuestion {
        val month = YearMonth.from(exit)
        val inUse =
            register.assets.values.filter {
                it.disposedOn == null && it.id !in register.sold && it.kind.inAdjustmentPeriod(it.inUseFrom, month)
            }
        val inAssets = inUse.flatMap { asset -> purchases(asset, register) }
        val linked =
            register.lines
                .filter { it.direction == AssetLinkDirection.PURCHASE }
                .map { inputs.vatLineId(InvoiceId(it.ref.invoiceId), it.ref.lineNo) }
                .toSet()
        val recent = inputs.vatLines(exit.minusMonths(CapitalAssetKind.ASSET.adjustmentMonths), exit.minusDays(1))
        val lineOf =
            invoices
                .findAll(recent.invoiceIds)
                .flatMap { invoice -> invoice.lines.map { inputs.vatLineId(invoice.id, it.lineNo) to (invoice to it) } }
                .toMap()
        val others =
            recent.lines
                .mapNotNull { vat ->
                    val deducted = vat.deductibleTax()?.takeIf { it.isPositive } ?: return@mapNotNull null
                    if (vat.id in linked) return@mapNotNull null
                    val (invoice, line) = lineOf[vat.id] ?: return@mapNotNull null
                    AssetPurchase(
                        invoice.id,
                        invoice.invoiceNumber,
                        invoice.supplierName,
                        line.lineNo,
                        line.description,
                        vat.taxPoint,
                        null,
                        null,
                        null,
                        null,
                        deducted,
                        null,
                    )
                }.sortedByDescending { it.taxPoint }
        return asked(CapitalAssetAnswerKey.SchemeExit(exit), CapitalAssetQuestionKind.SCHEME_EXIT, exit, null, null, inAssets + others)
    }

    /** Selling an asset on [sale] at [taxPoint]: a question while the asset is inside its adjustment period, else null. */
    private fun sale(
        sale: AssetInvoiceLine,
        taxPoint: LocalDate,
        register: Register,
    ): AskedQuestion? {
        val asset = register.assets[sale.assetId] ?: return null
        if (!asset.kind.inAdjustmentPeriod(asset.inUseFrom, YearMonth.from(taxPoint))) return null
        return asked(
            CapitalAssetAnswerKey.AssetSale(asset.id, InvoiceId(sale.ref.invoiceId)),
            CapitalAssetQuestionKind.ASSET_SALE,
            null,
            AssetSaleLine(InvoiceId(sale.ref.invoiceId), sale.invoiceNumber, sale.ref.lineNo, sale.description, taxPoint),
            QuestionAsset(asset.id, asset.name, asset.kind, asset.inUseFrom),
            purchases(asset, register),
        )
    }

    /** The live purchase lines of [asset], with the VAT each deducted in its own return. */
    private fun purchases(
        asset: Asset,
        register: Register,
    ): List<AssetPurchase> {
        val lines = register.purchasesOf(asset.id)
        val vat = assetVat.lines(lines.map { it.ref })
        return lines.map { line ->
            val own = vat[line.ref]
            AssetPurchase(
                InvoiceId(line.ref.invoiceId),
                line.invoiceNumber,
                line.partnerName,
                line.ref.lineNo,
                line.description,
                own?.taxPoint,
                asset.id,
                asset.name,
                asset.kind,
                asset.inUseFrom,
                own?.deduction?.deductedVatHuf,
                own?.deduction?.unknownReason,
            )
        }
    }

    /** The question of [key] with the owner's answer when it answered this very question, else the earlier answer as previous. */
    private fun asked(
        key: CapitalAssetAnswerKey,
        kind: CapitalAssetQuestionKind,
        exit: LocalDate?,
        sale: AssetSaleLine?,
        asset: QuestionAsset?,
        purchases: List<AssetPurchase>,
    ): AskedQuestion {
        val shown = mapOf("kind" to kind, "schemeExitDate" to exit, "sale" to sale, "asset" to asset, "purchases" to purchases)
        val hash = contentKey(json.write(shown).toByteArray())
        val stored = answers.find(key)
        val current = stored?.takeIf { it.questionHash == hash }?.state
        return AskedQuestion(
            key,
            CapitalAssetQuestion(
                kind = kind,
                schemeExitDate = exit,
                lastDayInScheme = exit?.minusDays(1),
                sale = sale,
                asset = asset,
                purchases = purchases,
                answer = current?.answer,
                previousAnswer = if (current == null) stored?.state?.answer else null,
                version = stored?.state?.version ?: CapitalAssetAnswerState.NONE_RECORDED,
            ),
            hash,
        )
    }
}
