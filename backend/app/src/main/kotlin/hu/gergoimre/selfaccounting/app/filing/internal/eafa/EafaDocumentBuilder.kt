package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.filing.api.A60LineSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeThousandForint
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import hu.gergoimre.selfaccounting.nav.eafa.declaration.AnalyticsItem
import hu.gergoimre.selfaccounting.nav.eafa.declaration.AnalyticsPartner
import hu.gergoimre.selfaccounting.nav.eafa.declaration.AnalyticsPosition
import hu.gergoimre.selfaccounting.nav.eafa.declaration.CorrectionReasons
import hu.gergoimre.selfaccounting.nav.eafa.declaration.DeclarationHeader
import hu.gergoimre.selfaccounting.nav.eafa.declaration.ModificationReference
import hu.gergoimre.selfaccounting.nav.eafa.declaration.PartnerStatus
import hu.gergoimre.selfaccounting.nav.eafa.declaration.PositionType
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementCategory
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementDocument
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementHeader
import hu.gergoimre.selfaccounting.nav.eafa.declaration.StatementServiceLine
import hu.gergoimre.selfaccounting.nav.eafa.declaration.VatDeclarationDocument
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** The approved version a NAV submission is built from: its period, its input invoices and its stored figures. */
data class ApprovedReturn(
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val inputInvoiceIds: List<InvoiceId>,
    val vat: VatResultSnapshot,
)

/** What the analytics needs of an invoice beyond its VAT lines; the partner is the supplier of a purchase, the customer of a sale. */
data class SourceDocument(
    val number: String?,
    val issueDate: LocalDate?,
    val partnerName: String?,
    val partnerTaxNumber: String?,
)

/** Everything read for one build: [lines] and [currentInvoiceIds] as the inputs give them now. */
data class EafaSource(
    val approved: ApprovedReturn,
    val lines: List<VatLine>,
    val currentInvoiceIds: List<InvoiceId>,
    val documents: Map<InvoiceId, SourceDocument>,
    val inputIssues: List<Issue>,
)

/** The analytics header: the taxpayer's 8-digit törzsszám, the period's frequency and what NAV's versions say. */
data class VatHeaderPlan(
    val taxNumber: String,
    val frequency: String,
    val version: Int,
    val method: String,
    val navCorrection: Boolean = false,
    val reference: ModificationReference? = null,
)

/** Who files the A60: the own community VAT number, the 11-digit adószám, the adóazonosító jel and, for a sole trader, the name. */
data class StatementFiler(
    val ownEuVatNumber: String,
    val taxNumber: String,
    val taxId: String,
    val surname: String?,
    val firstName: String?,
)

/** The documents for NAV, or the blocking issues that stop them; never both. [lineInvoices]: the invoice of each analytics line. */
data class EafaDraft(
    val vat: VatDeclarationDocument?,
    val a60: StatementDocument?,
    val issues: List<Issue>,
    val lineInvoices: List<LineInvoice> = emptyList(),
)

/**
 * Builds the eÁFA analytics and A60 of an approved VAT return from the invoices it was computed
 * from, coded as [EafaCases] says, and proves they are what the owner approved: the analytics summed
 * per return row and rounded (spec p. 71) must equal the stored rows, and the A60 partner lines the
 * stored ones. Any gap or difference is a blocking issue and nothing is built.
 */
object EafaDocumentBuilder {
    private const val INVOICE_PREFIX = "invoice:"

    fun build(
        source: EafaSource,
        header: VatHeaderPlan,
        filer: StatementFiler,
    ): EafaDraft {
        val issues = mutableListOf<Issue>()
        val approved = source.approved
        issues += source.inputIssues.filter { it.blocking }
        if (approved.vat.vatStatus == VatStatus.SMALL_BUSINESS_EXEMPT) issues += issue("EAFA_EXEMPT_STATUS", blocking = true)
        issues += invoiceSetIssues(approved.inputInvoiceIds, source.currentInvoiceIds)
        val assetRows =
            CAPITAL_ASSET_ROWS.filter { code ->
                approved.vat.rows[code]?.let { it.base.signum() != 0 || it.tax.signum() != 0 } ==
                    true
            }
        if (assetRows.isNotEmpty()) {
            issues +=
                issue("EAFA_CAPITAL_ASSET_ADJUSTMENT", blocking = true, "rows" to assetRows.joinToString(", "))
        }
        val coded = codedLines(source, issues)
        val items = coded.map { it.toItem() }
        issues += rowIssues(coded, approved.vat)
        val a60 = if (approved.vat.a60.isEmpty()) null else EafaStatementBuilder.statement(approved, header, filer, issues)
        issues += EafaStatementBuilder.issues(source.lines, approved.vat.a60)
        if (issues.isNotEmpty()) return EafaDraft(null, null, issues.distinct())
        val vat =
            VatDeclarationDocument(
                DeclarationHeader(
                    header.taxNumber,
                    header.frequency,
                    approved.periodStart,
                    approved.periodEnd,
                    header.version,
                    header.method,
                    header.navCorrection,
                    header.reference,
                ),
                items,
                summary(approved.vat),
            )
        return EafaDraft(vat, a60, emptyList(), coded.map { LineInvoice(it.invoiceId, checkNotNull(it.document.number)) })
    }

    /**
     * The `declarationSummary` from the approved rows, in thousand forints (spec pp. 71–73): row 82 as
     * the residual (left out when 0), row 83 as the accounted tax, then row 84 (also when 0) or, for a
     * negative balance, row 86 carried forward. A refund is never claimed (VatEngine).
     */
    fun summary(vat: VatResultSnapshot): DeclarationSummaryFigures {
        fun tax(code: String) = vat.rows[code]?.tax ?: BigDecimal.ZERO
        val accounted = tax("83").longValueExact()
        return DeclarationSummaryFigures(
            residualTax = tax("82").longValueExact().takeIf { it != 0L },
            accountedTax = accounted,
            payableTax = if (accounted >= 0) tax("84").longValueExact() else null,
            deductibleTax = null,
            transferableTax = if (accounted < 0) tax("86").longValueExact() else null,
        )
    }

    private fun invoiceSetIssues(
        approved: List<InvoiceId>,
        current: List<InvoiceId>,
    ): List<Issue> {
        val added = current.toSet() - approved.toSet()
        val removed = approved.toSet() - current.toSet()
        if (added.isEmpty() && removed.isEmpty()) return emptyList()
        return listOf(
            issue(
                "EAFA_INPUTS_CHANGED",
                blocking = true,
                "added" to added.size,
                "removed" to removed.size,
                "invoiceIds" to (added + removed).joinToString(","),
            ),
        )
    }

    /** One coded analytics line: one invoice, one tax point, one tax code, one deductible share (spec pp. 51, 67–69). */
    private data class CodedLine(
        val invoiceId: InvoiceId,
        val document: SourceDocument,
        val partner: AnalyticsPartner,
        val taxPoint: LocalDate,
        val coding: EafaCoding,
        val share: BigDecimal,
        val net: Money,
        /** The VAT of the line: the invoice's for a domestic line, computed at the line's rate for a reverse charge. */
        val tax: Money,
    ) {
        private val deducts: Boolean get() = coding.deductibleRow != null

        val deducted: Money get() = if (deducts) tax * share else Forint.ZERO

        fun toItem(): AnalyticsItem {
            val positions = mutableListOf<AnalyticsPosition>()
            if (coding.payableRow != null) positions += AnalyticsPosition(PositionType.PAYABLE, net.amount, tax.amount)
            if (coding.deductiblePosition) {
                val limited = deducts && share.compareTo(BigDecimal.ONE) != 0
                positions +=
                    AnalyticsPosition(
                        PositionType.DEDUCTIBLE,
                        net.amount,
                        if (deducts) tax.amount else BigDecimal.ZERO,
                        deductionRate = if (limited) share else null,
                        deductionAmount = if (limited) deducted.amount else null,
                    )
            }
            if (coding.otherRows.isNotEmpty()) positions += AnalyticsPosition(PositionType.OTHER, net.amount, BigDecimal.ZERO)
            return AnalyticsItem(
                checkNotNull(document.number),
                checkNotNull(document.issueDate),
                taxPoint,
                partner,
                coding.standardTaxCode,
                positions,
            )
        }
    }

    private fun codedLines(
        source: EafaSource,
        issues: MutableList<Issue>,
    ): List<CodedLine> {
        val grouped = linkedMapOf<List<Any>, CodedLine>()
        for (line in source.lines.sortedBy { it.id }) {
            val coded = codedLine(line, source, issues) ?: continue
            val key = listOf(coded.invoiceId, coded.taxPoint, coded.coding.standardTaxCode, coded.share.stripTrailingZeros())
            val earlier = grouped[key]
            grouped[key] = earlier?.copy(net = earlier.net + coded.net, tax = earlier.tax + coded.tax) ?: coded
        }
        return grouped.values.toList()
    }

    /** [line] coded for the analytics; null when it is left out, or when it cannot be coded (its blocking issue added to [issues]). */
    private fun codedLine(
        line: VatLine,
        source: EafaSource,
        issues: MutableList<Issue>,
    ): CodedLine? {
        val invoiceId = InvoiceId(UUID.fromString(line.id.removePrefix(INVOICE_PREFIX).substringBefore('/')))
        val ref = listOf("invoiceId" to invoiceId, "invoiceIds" to invoiceId, "line" to line.id)
        val document = source.documents[invoiceId] ?: SourceDocument(null, null, null, null)
        val domesticTaxNumber = document.partnerTaxNumber?.filter(Char::isDigit)?.takeIf { it.length >= TORZSSZAM_DIGITS }
        val coding =
            when (val coded = EafaCases.coding(line, domesticTaxNumber != null)) {
                is EafaCases.Coded.As -> {
                    coded.coding
                }

                EafaCases.Coded.Omitted -> {
                    return null
                }

                EafaCases.Coded.NoRow -> {
                    issues += noRowIssue(line, ref)
                    return null
                }
            }
        val partner = partner(line, document, domesticTaxNumber)
        val missing =
            listOfNotNull(
                "number".takeIf { document.number.isNullOrBlank() },
                "issueDate".takeIf { document.issueDate == null },
                "partnerName".takeIf { document.partnerName.isNullOrBlank() },
                "partnerTaxNumber".takeIf { partner == null },
            )
        if (partner == null || missing.isNotEmpty()) {
            issues +=
                issue(
                    "EAFA_SOURCE_DOCUMENT_INCOMPLETE",
                    blocking = true,
                    ref + ("number" to (document.number ?: "–")) + ("missing" to missing.joinToString(", ")),
                )
            return null
        }
        val tax = if (line.treatment in REVERSE_CHARGED) line.netHuf * line.rate else line.vatHuf
        return CodedLine(invoiceId, document, partner, line.taxPoint, coding, line.deductibleShare, line.netHuf, tax)
    }

    private fun noRowIssue(
        line: VatLine,
        ref: List<Pair<String, Any?>>,
    ): Issue {
        val noDeduction = line.treatment == VatTreatment.DOMESTIC_PURCHASE && line.deductibleShare.signum() == 0
        return issue(
            "EAFA_NO_TABLE_ROW",
            blocking = true,
            ref + ("treatment" to line.treatment) + ("rate" to line.rate),
            variant = if (noDeduction) "noDeduction" else null,
        )
    }

    /**
     * Rows 35, 75 and 77 rest on the owner's own answers and asset marks (Áfa tv. 135–136. §), and no official NAV
     * table confirmed their eÁFA codes: such a return is filed by hand.
     */
    private val CAPITAL_ASSET_ROWS = listOf("35", "75", "77")

    /** Lines whose tax the buyer computes at the line's rate: reverse-charged services and EU goods acquisitions. */
    private val REVERSE_CHARGED =
        setOf(VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.NON_EU_SERVICE_PURCHASE, VatTreatment.EU_GOODS_PURCHASE)

    /** The partner as the analytics names it (spec pp. 57–59); null when a required tax identifier is missing. */
    private fun partner(
        line: VatLine,
        document: SourceDocument,
        domesticTaxNumber: String?,
    ): AnalyticsPartner? =
        when (line.treatment) {
            in EU_LINES -> {
                normalizedEuVatNumber(line.counterpartyEuVatNumber)?.let {
                    AnalyticsPartner(PartnerStatus.OTHER, document.partnerName, communityVatNumber = it)
                }
            }

            VatTreatment.NON_EU_SERVICE_PURCHASE -> {
                AnalyticsPartner(PartnerStatus.OTHER, document.partnerName)
            }

            else -> {
                domesticTaxNumber?.let {
                    AnalyticsPartner(PartnerStatus.DOMESTIC, document.partnerName, taxNumber = it.take(TORZSSZAM_DIGITS))
                }
            }
        }

    /** Each coded row, summed in forints and rounded once (spec p. 71), against the approved row. */
    private fun rowIssues(
        coded: List<CodedLine>,
        vat: VatResultSnapshot,
    ): List<Issue> {
        val base = mutableMapOf<String, MutableList<Money>>()
        val tax = mutableMapOf<String, MutableList<Money>>()

        fun add(
            row: String,
            b: Money,
            t: Money,
        ) {
            base.getOrPut(row) { mutableListOf() } += b
            tax.getOrPut(row) { mutableListOf() } += t
        }
        for (line in coded) {
            line.coding.payableRow?.let { add(it, line.net, line.tax) }
            line.coding.deductibleRow?.let { add(it, line.net, line.deducted) }
            line.coding.otherRows.forEach { add(it, line.net, Forint.ZERO) }
        }
        val rows = (EafaCases.CODED_ROWS + vat.rows.keys.filter { it !in EafaCases.TOTAL_ROWS && it !in CAPITAL_ASSET_ROWS }).sorted()
        return rows.mapNotNull { code ->
            val ourBase = thousands(base[code].orEmpty().sum(Forint.HUF))
            val ourTax = thousands(tax[code].orEmpty().sum(Forint.HUF))
            val stored = vat.rows[code]
            val approvedBase = stored?.base ?: BigDecimal.ZERO
            val approvedTax = stored?.tax ?: BigDecimal.ZERO
            if (ourBase.compareTo(approvedBase) == 0 && ourTax.compareTo(approvedTax) == 0) {
                null
            } else {
                issue(
                    "EAFA_ROW_MISMATCH",
                    blocking = true,
                    "row" to code,
                    "analyticsBase" to ourBase,
                    "analyticsTax" to ourTax,
                    "approvedBase" to approvedBase,
                    "approvedTax" to approvedTax,
                )
            }
        }
    }
}
