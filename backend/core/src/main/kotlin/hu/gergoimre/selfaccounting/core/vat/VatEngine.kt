package hu.gergoimre.selfaccounting.core.vat

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeThousandForint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.VatRate
import hu.gergoimre.selfaccounting.core.rules.VatRates
import hu.gergoimre.selfaccounting.core.time.DateRange
import java.math.BigDecimal
import java.time.LocalDate

/** How one invoice line is treated for VAT. Anything the engine does not support is [UNSUPPORTED] and blocks the period. */
enum class VatTreatment {
    /** Domestic sale with Hungarian VAT (row 05/06/07 by rate). */
    DOMESTIC_SALE,

    /** B2B service to a business in another member state under Áfa tv. 37. § (1): rows 91 + 92, A60 sheet 03. */
    EU_B2B_SERVICE_SALE,

    /** Service with place of supply outside the EU (B2B, 37. § (1)): row 91 only. */
    NON_EU_SERVICE_SALE,

    /** Domestic purchase with Hungarian VAT charged by the supplier (row 64/65/66 by rate). */
    DOMESTIC_PURCHASE,

    /** Service from a supplier registered in another member state, reverse charged (rows 18 + 67, A60 sheet 04). */
    EU_SERVICE_PURCHASE,

    /** Service from a third-country supplier, reverse charged under Áfa tv. 140. § a) (rows 27 + 67). */
    NON_EU_SERVICE_PURCHASE,

    /** Purchase with no VAT effect (AAM supplier, foreign VAT charged, private person, goods imported from outside the EU). */
    NO_VAT_PURCHASE,

    /**
     * Goods from a supplier in another member state, an intra-Community acquisition the buyer self-assesses
     * (Áfa tv. 19. § a)) at the Hungarian rate of the goods: rows 12–14 by rate + 69, A60 sheet 02.
     */
    EU_GOODS_PURCHASE,

    /**
     * Import VAT the customs authority set in its decision (Áfa tv. 155. §), deductible once paid
     * (120. § c) ca), 127. § (1) c) ca)): row 70. Only the decision carries it, never the foreign seller's invoice.
     */
    IMPORT_VAT,

    /** OSS, domestic reverse charge (142. §), self-assessed import (156. §) and every other case: stop and ask. */
    UNSUPPORTED,
    ;

    /** Whether a purchase (an INBOUND invoice) can have this treatment; UNSUPPORTED fits both directions. */
    val inbound: Boolean get() = this == UNSUPPORTED || this in PURCHASES

    /** Whether a sale (an OUTBOUND invoice) can have this treatment; UNSUPPORTED fits both directions. */
    val outbound: Boolean get() = this == UNSUPPORTED || this !in PURCHASES

    private companion object {
        val PURCHASES =
            setOf(DOMESTIC_PURCHASE, EU_SERVICE_PURCHASE, NON_EU_SERVICE_PURCHASE, NO_VAT_PURCHASE, EU_GOODS_PURCHASE, IMPORT_VAT)
    }
}

/**
 * One VAT-relevant invoice line, already converted to HUF at the rate the law requires and dated at
 * its tax point (teljesítés, or the 58./59. § date). [vatHuf] is the VAT shown on the invoice for
 * domestic lines; for reverse-charged purchases the engine computes it at [rate].
 */
data class VatLine(
    val id: String,
    val taxPoint: LocalDate,
    val treatment: VatTreatment,
    val netHuf: Money,
    val rate: BigDecimal,
    val vatHuf: Money = Forint.ZERO,
    val counterpartyEuVatNumber: String? = null,
    /** Share of input VAT that may be deducted (e.g. 0.7 for a mixed-use phone). */
    val deductibleShare: BigDecimal = BigDecimal.ONE,
    /** Where the line comes from and why it is treated so, shown to the owner. */
    val note: Text? = null,
    val kind: VatLineKind = VatLineKind.SUPPLY,
    /** The owner marked this purchase as a tárgyi eszköz: its deducted VAT is also shown on row 77. */
    val capitalAsset: Boolean = false,
) {
    /**
     * The input VAT this purchase deducts under the VAT scheme: the invoice's VAT, or the tax the buyer
     * self-assesses, times [deductibleShare]; null for a line that deducts nothing.
     */
    fun deductibleTax(): Money? =
        if (kind != VatLineKind.SUPPLY) {
            null
        } else {
            when (treatment) {
                VatTreatment.DOMESTIC_PURCHASE, VatTreatment.IMPORT_VAT -> {
                    vatHuf * deductibleShare
                }

                VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.NON_EU_SERVICE_PURCHASE, VatTreatment.EU_GOODS_PURCHASE -> {
                    netHuf * rate * deductibleShare
                }

                else -> {
                    null
                }
            }
        }
}

/** What a [VatLine] puts in the return. */
enum class VatLineKind {
    /** A supply or purchase, in the rows its [VatLine.treatment] names. */
    SUPPLY,

    /**
     * Input VAT deducted in an earlier period that a cancelling invoice takes back (Áfa tv. 153/C. § (1)):
     * [VatLine.vatHuf] is what was deducted, a payable-increasing item on row 31.
     */
    DEDUCTION_REVERSAL,
}

/**
 * One row of the '65 return main sheets, rounded to whole thousand forints as filed, but held in
 * forints: the thousands figure is made only where the form is written ([Money.amountInUnitsOf]).
 */
data class VatReturnRow(
    val code: String,
    val base: Money,
    val tax: Money,
)

enum class A60Sheet(
    val code: String,
) {
    /** Intra-Community acquisitions of goods; the 26A60 guide maps the 2665 acquisition rows to it. */
    GOODS_ACQUIRED("02"),
    SERVICES_SUPPLIED("03"),
    SERVICES_RECEIVED("04"),
}

/** One partner line of the A60 recapitulative statement, in forints before the form's rounding. */
data class A60Line(
    val sheet: A60Sheet,
    val euVatNumber: String,
    val netHuf: Money,
)

data class VatPeriodResult(
    val period: DateRange,
    val vatStatus: VatStatus?,
    val rows: Map<String, VatReturnRow>,
    val a60: List<A60Line>,
    /** Row 84: payable, whole thousand forints (in forints). */
    val payable: Money,
    /** Row 86: claim carried to the next period, whole thousand forints (in forints). */
    val carryForward: Money,
    /** Whether a '65 return must be filed for this period at all. */
    val returnRequired: Boolean,
    val a60Required: Boolean,
    /** AAM taxpayer filing because of reverse charge or EU trade: the "mentes státusz" box on the main sheet. */
    val exemptStatusBox: Boolean,
    val issues: List<Issue>,
) {
    val isBlocked: Boolean get() = issues.any { it.blocking }

    fun row(code: String): VatReturnRow = rows[code] ?: VatReturnRow(code, Forint.ZERO, Forint.ZERO)
}

/**
 * Builds one VAT period: the '65 rows, the A60 lines and whether filing is required. Row meanings and
 * rounding follow the 2665 kitöltési útmutató: every amount is entered in thousand forints with
 * general rounding; row 36 sums rows 01–35, row 76 sums rows 63–75, row 83 = 36 − 76 − 82.
 *
 * A refund (row 85) is never claimed: a monthly filer needs a claim of at least 1 million forints, and
 * carrying the claim forward is always allowed (Áfa tv. 153/A. §), so the engine puts any negative
 * balance in row 86.
 */
class VatEngine(
    /** The rate rows (05–07, 64–66) of the period's year come from here. */
    private val ruleBook: RuleBook,
) {
    fun computePeriod(
        profile: TaxpayerProfile,
        period: DateRange,
        lines: List<VatLine>,
        /** Row 82: previous period's row 86, whole thousand forints (in forints). */
        carriedForwardClaim: Money = Forint.ZERO,
        /** Row 35, as the owner gave it; null when the period has none. */
        capitalAssetAdjustment: CapitalAssetAdjustment? = null,
        /** Row 75: the extra deductible VAT on a capital asset, as the owner gave it; null when the period has none. */
        capitalAssetExtraDeduction: Money? = null,
    ): VatPeriodResult {
        carriedForwardClaim.requireCurrency(Forint.HUF)
        capitalAssetAdjustment?.base?.requireCurrency(Forint.HUF)
        capitalAssetAdjustment?.tax?.requireCurrency(Forint.HUF)
        capitalAssetExtraDeduction?.requireCurrency(Forint.HUF)
        lines.forEach {
            it.netHuf.requireCurrency(Forint.HUF)
            it.vatHuf.requireCurrency(Forint.HUF)
        }
        val end = requireNotNull(period.end) { "A VAT period needs an end date" }
        val issues = mutableListOf<Issue>()
        val inPeriod = lines.filter { period.contains(it.taxPoint) }

        val statuses = days(period.start, end).filter(profile::isActiveOn).map(profile::vatStatusOn).distinct()
        val status = statuses.singleOrNull()
        val range = listOf<Pair<String, Any>>("from" to period.start, "to" to end)
        issues += statusIssues(statuses, range)
        issues += lineIssues(inPeriod, profile.hasEuVatNumberOn(end), range)

        val exempt = status == VatStatus.SMALL_BUSINESS_EXEMPT
        val year = period.start.year
        val rates = if (ruleBook.has(year)) ruleBook.forYear(year).vatRates.value else null
        if (rates == null) {
            issues +=
                Template("issue.RULES_MISSING.vatPeriod", "No rule book for {year}: the VAT rate rows of {from}..{to} cannot be filled")
                    .issue(blocking = true, range + ("year" to year))
        }
        val rows = rowsOf(inPeriod, capitalAssetAdjustment, capitalAssetExtraDeduction, exempt, rates, issues).toMutableMap()
        val balance = addTotalRows(rows, carriedForwardClaim)
        val payable = if (balance.isPositive) balance else Forint.ZERO
        val carryForward = if (balance.isNegative) -balance else Forint.ZERO

        val a60 = a60Lines(inPeriod)
        val active = days(period.start, end).any(profile::isActiveOn)
        val returnRequired = active && returnRequired(status, inPeriod, a60)
        checkRow92MatchesA60(rows, a60, issues)

        return VatPeriodResult(
            period = period,
            vatStatus = status,
            rows = rows.filterValues { !it.base.isZero || !it.tax.isZero || it.code in ALWAYS_SHOWN },
            a60 = a60,
            payable = payable,
            carryForward = carryForward,
            returnRequired = returnRequired,
            a60Required = a60.isNotEmpty(),
            exemptStatusBox = exempt && returnRequired,
            issues = issues,
        )
    }

    private fun statusIssues(
        statuses: List<VatStatus?>,
        range: List<Pair<String, Any>>,
    ): List<Issue> =
        when {
            null in statuses -> {
                listOf(
                    Template("issue.VAT_STATUS_MISSING", "No VAT status recorded for part of {from}..{to}")
                        .issue(blocking = true, range),
                )
            }

            statuses.size > 1 -> {
                listOf(
                    Template(
                        "issue.VAT_STATUS_CHANGED",
                        "VAT status changes inside {from}..{to}: split period, needs a manual return",
                    ).issue(blocking = true, range),
                )
            }

            else -> {
                emptyList()
            }
        }

    /** Lines this app cannot file, and EU lines without the VAT numbers the A60 needs. */
    private fun lineIssues(
        inPeriod: List<VatLine>,
        hasCommunityVatNumber: Boolean,
        range: List<Pair<String, Any>>,
    ): List<Issue> =
        buildList {
            inPeriod.filter { it.treatment == VatTreatment.UNSUPPORTED }.forEach {
                add(
                    if (it.note == null) {
                        Template("issue.VAT_UNSUPPORTED.noNote", "Line {line} (no note) is a VAT case this app does not file")
                            .issue(blocking = true, "line" to it.id)
                    } else {
                        Template("issue.VAT_UNSUPPORTED", "Line {line} ({note}) is a VAT case this app does not file")
                            .issue(blocking = true, "line" to it.id, "note" to it.note)
                    },
                )
            }
            inPeriod.filter { it.treatment in EU_TREATMENTS && it.counterpartyEuVatNumber.isNullOrBlank() }.forEach {
                add(
                    Template("issue.EU_VAT_NUMBER_MISSING", "Line {line} needs the partner's EU VAT number for the A60")
                        .issue(blocking = true, "line" to it.id),
                )
            }
            if (inPeriod.any { it.treatment in EU_TREATMENTS } && !hasCommunityVatNumber) {
                add(
                    Template("issue.NO_COMMUNITY_VAT_NUMBER", "EU transactions in {from}..{to} but no EU VAT number recorded")
                        .issue(blocking = true, range),
                )
            }
        }

    /** The rows the lines fill, each summed at full precision and rounded once. */
    private fun rowsOf(
        inPeriod: List<VatLine>,
        capitalAssetAdjustment: CapitalAssetAdjustment?,
        capitalAssetExtraDeduction: Money?,
        exempt: Boolean,
        rates: VatRates?,
        issues: MutableList<Issue>,
    ): Map<String, VatReturnRow> {
        val acc = RowAccumulator()
        capitalAssetRows(inPeriod, capitalAssetAdjustment, capitalAssetExtraDeduction, exempt, acc)
        for (line in inPeriod) {
            if (line.kind == VatLineKind.DEDUCTION_REVERSAL) {
                acc.add(DEDUCTION_REVERSAL_ROW, Forint.ZERO, line.vatHuf)
                continue
            }
            when (line.treatment) {
                VatTreatment.DOMESTIC_SALE -> {
                    domesticSale(line, exempt, rates, acc, issues)
                }

                VatTreatment.EU_B2B_SERVICE_SALE -> {
                    acc.add("91", line.netHuf, Forint.ZERO)
                    acc.add("92", line.netHuf, Forint.ZERO)
                }

                VatTreatment.NON_EU_SERVICE_SALE -> {
                    acc.add("91", line.netHuf, Forint.ZERO)
                }

                VatTreatment.DOMESTIC_PURCHASE,
                VatTreatment.EU_SERVICE_PURCHASE,
                VatTreatment.NON_EU_SERVICE_PURCHASE,
                VatTreatment.EU_GOODS_PURCHASE,
                VatTreatment.IMPORT_VAT,
                -> {
                    purchase(line, exempt, rates, acc, issues)
                }

                VatTreatment.NO_VAT_PURCHASE, VatTreatment.UNSUPPORTED -> {
                    // Neither has a row in the return.
                }
            }
        }
        return acc.rounded()
    }

    /**
     * Rows 35 and 75, the owner's answers to the capital asset questions, and row 77: the base and the deducted VAT
     * of the period's purchase lines that are capital assets (none for an AAM taxpayer, who deducts nothing).
     */
    private fun capitalAssetRows(
        inPeriod: List<VatLine>,
        adjustment: CapitalAssetAdjustment?,
        extraDeduction: Money?,
        exempt: Boolean,
        acc: RowAccumulator,
    ) {
        adjustment?.let { acc.add(CAPITAL_ASSET_ADJUSTMENT_ROW, it.base, it.tax) }
        extraDeduction?.let { acc.add(CAPITAL_ASSET_EXTRA_DEDUCTION_ROW, Forint.ZERO, it) }
        if (exempt) return
        for (line in inPeriod.filter { it.capitalAsset }) {
            val deducted = line.deductibleTax()
            if (deducted != null && !deducted.isZero) acc.add(CAPITAL_ASSET_PURCHASE_ROW, line.netHuf, deducted)
        }
    }

    /** A purchase with a row in the return; an AAM taxpayer deducts nothing (rows 64–70 stay empty). */
    private fun purchase(
        line: VatLine,
        exempt: Boolean,
        rates: VatRates?,
        acc: RowAccumulator,
        issues: MutableList<Issue>,
    ) {
        when (line.treatment) {
            VatTreatment.DOMESTIC_PURCHASE -> {
                if (!exempt) {
                    acc.add(rateRow(line, rates, VatRate::purchaseRow, issues), line.netHuf, deducted(line))
                }
            }

            VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.NON_EU_SERVICE_PURCHASE -> {
                val tax = line.netHuf * line.rate
                acc.add(if (line.treatment == VatTreatment.EU_SERVICE_PURCHASE) "18" else "27", line.netHuf, tax)
                if (!exempt) acc.add("67", line.netHuf, deducted(line))
            }

            VatTreatment.EU_GOODS_PURCHASE -> {
                goodsAcquisition(line, exempt, rates, acc, issues)
            }

            VatTreatment.IMPORT_VAT -> {
                // Customs already collected the tax; only its deduction is in the return.
                if (!exempt) acc.add(IMPORT_VAT_ROW, line.netHuf, deducted(line))
            }

            else -> {
                error("${line.treatment} is not a purchase with a row")
            }
        }
    }

    private fun deducted(line: VatLine): Money = checkNotNull(line.deductibleTax()) { "${line.treatment} deducts nothing" }

    private fun domesticSale(
        line: VatLine,
        exempt: Boolean,
        rates: VatRates?,
        acc: RowAccumulator,
        issues: MutableList<Issue>,
    ) {
        if (!exempt) {
            acc.add(rateRow(line, rates, VatRate::saleRow, issues), line.netHuf, line.vatHuf)
        } else if (!line.vatHuf.isZero) {
            issues +=
                Template("issue.AAM_INVOICE_WITH_VAT", "Line {line} charges VAT while the taxpayer has the small business VAT exemption")
                    .issue(blocking = true, "line" to line.id)
        }
    }

    /**
     * Self-assessed at the Hungarian rate of the goods (Áfa tv. 82. §), payable in the rate's acquisition
     * row and deductible in row 69 (120. § b)). A small business exempt buyer may be outside the
     * acquisition rules below 10 000 euros a year (20. § (1) d) db), (2)), which this app does not track.
     */
    private fun goodsAcquisition(
        line: VatLine,
        exempt: Boolean,
        rates: VatRates?,
        acc: RowAccumulator,
        issues: MutableList<Issue>,
    ) {
        if (exempt) {
            issues +=
                Template(
                    "issue.EU_GOODS_WHILE_EXEMPT",
                    "Line {line} is goods from another member state while the taxpayer has the small business VAT exemption " +
                        "(VAT Act § 20 (1) d), 10 000 euro limit): this app does not file it",
                ).issue(blocking = true, "line" to line.id)
            return
        }
        val tax = line.netHuf * line.rate
        acc.add(rateRow(line, rates, VatRate::acquisitionRow, issues), line.netHuf, tax)
        acc.add(GOODS_ACQUISITION_DEDUCTION_ROW, line.netHuf, deducted(line))
    }

    /** Adds rows 36, 76 and 82–86 and returns the balance of row 83. */
    private fun addTotalRows(
        rows: MutableMap<String, VatReturnRow>,
        carriedForwardClaim: Money,
    ): Money {
        val payableTax = PAYABLE_ROWS.mapNotNull { rows[it]?.tax }.sum(Forint.HUF)
        val payableBase = PAYABLE_ROWS.mapNotNull { rows[it]?.base }.sum(Forint.HUF)
        val deductibleTax = DEDUCTIBLE_ROWS.mapNotNull { rows[it]?.tax }.sum(Forint.HUF)
        val deductibleBase = DEDUCTIBLE_ROWS.mapNotNull { rows[it]?.base }.sum(Forint.HUF)
        rows["36"] = VatReturnRow("36", payableBase, payableTax)
        rows["76"] = VatReturnRow("76", deductibleBase, deductibleTax)
        rows["82"] = VatReturnRow("82", Forint.ZERO, carriedForwardClaim)
        val balance = payableTax - deductibleTax - carriedForwardClaim
        rows["83"] = VatReturnRow("83", Forint.ZERO, balance)
        rows["84"] = VatReturnRow("84", Forint.ZERO, if (balance.isPositive) balance else Forint.ZERO)
        rows["86"] = VatReturnRow("86", Forint.ZERO, if (balance.isNegative) -balance else Forint.ZERO)
        return balance
    }

    /** Whether an active period needs a return, given the VAT status that held all through it. */
    private fun returnRequired(
        status: VatStatus?,
        inPeriod: List<VatLine>,
        a60: List<A60Line>,
    ): Boolean =
        when (status) {
            VatStatus.STANDARD -> {
                true
            }

            // Art. 2. melléklet I/B/3.4 + Áfa tv. 257. §: an AAM taxpayer files only for a period with
            // self-assessed tax or A60 trade (it has no deduction right to exercise).
            VatStatus.SMALL_BUSINESS_EXEMPT -> {
                a60.isNotEmpty() ||
                    inPeriod.any {
                        it.treatment == VatTreatment.EU_SERVICE_PURCHASE || it.treatment == VatTreatment.NON_EU_SERVICE_PURCHASE
                    }
            }

            null -> {
                true
            }
        }

    private fun a60Lines(lines: List<VatLine>): List<A60Line> =
        lines
            .filter { it.treatment in EU_TREATMENTS }
            .filterNot { it.counterpartyEuVatNumber.isNullOrBlank() }
            .groupBy { a60Sheet(it.treatment) to it.counterpartyEuVatNumber!!.replace(" ", "").uppercase() }
            .map { (key, group) ->
                A60Line(key.first, key.second, group.map { it.netHuf }.sum(Forint.HUF))
            }.sortedWith(compareBy({ it.sheet }, { it.euVatNumber }))

    private fun a60Sheet(treatment: VatTreatment): A60Sheet =
        when (treatment) {
            VatTreatment.EU_B2B_SERVICE_SALE -> A60Sheet.SERVICES_SUPPLIED
            VatTreatment.EU_GOODS_PURCHASE -> A60Sheet.GOODS_ACQUIRED
            else -> A60Sheet.SERVICES_RECEIVED
        }

    /**
     * Row 92 must equal the A60 sheet 03 total, row 18 the sheet 04 total and rows 12–14 the sheet 02
     * total, each rounded to thousands.
     */
    private fun checkRow92MatchesA60(
        rows: Map<String, VatReturnRow>,
        a60: List<A60Line>,
        issues: MutableList<Issue>,
    ) {
        fun total(sheet: A60Sheet) =
            a60
                .filter { it.sheet == sheet }
                .map { it.netHuf }
                .sum(Forint.HUF)
                .toWholeThousandForint()
        for ((sheet, sheetRows) in A60_ROWS) {
            val rowBase = sheetRows.mapNotNull { rows[it]?.base }.sum(Forint.HUF)
            if (rowBase.compareTo(total(sheet)) != 0) {
                issues +=
                    Template(
                        "issue.A60_MISMATCH",
                        "Row {row} ({rowBase#thousandHuf}) differs from A60 sheet {sheet} ({sheetTotal#thousandHuf})",
                    ).issue(
                        blocking = true,
                        "row" to sheetRows.joinToString("+"),
                        "rowBase" to rowBase.amountInUnitsOf(Forint.THOUSAND),
                        "sheet" to sheet.code,
                        "sheetTotal" to total(sheet).amountInUnitsOf(Forint.THOUSAND),
                    )
            }
        }
    }

    /** The row of [line]'s rate in the year's [rates]; a rate the year does not have blocks (no rates: the period already blocks). */
    private fun rateRow(
        line: VatLine,
        rates: VatRates?,
        row: (VatRate) -> String,
        issues: MutableList<Issue>,
    ): String {
        val rate = rates?.of(line.rate)
        if (rate == null) {
            if (rates != null) {
                issues +=
                    Template("issue.VAT_RATE_UNSUPPORTED.line", "Line {line} has VAT rate {rate}")
                        .issue(blocking = true, "line" to line.id, "rate" to line.rate)
            }
            return UNSUPPORTED_RATE
        }
        return row(rate)
    }

    /** Sums lines per row at full precision and rounds each row once, as the form expects. */
    private class RowAccumulator {
        private val base = linkedMapOf<String, Money>()
        private val tax = linkedMapOf<String, Money>()

        fun add(
            row: String,
            net: Money,
            vat: Money,
        ) {
            base.merge(row, net, Money::plus)
            tax.merge(row, vat, Money::plus)
        }

        fun rounded(): Map<String, VatReturnRow> =
            base.keys.filter { it != UNSUPPORTED_RATE }.associateWith {
                VatReturnRow(it, base.getValue(it).toWholeThousandForint(), tax.getValue(it).toWholeThousandForint())
            }
    }

    private fun days(
        from: LocalDate,
        to: LocalDate,
    ): List<LocalDate> = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()

    companion object {
        /** The accumulator key of lines whose rate has no row; never written to the return. */
        private const val UNSUPPORTED_RATE = "UNSUPPORTED_RATE"
        private val EU_TREATMENTS =
            setOf(VatTreatment.EU_B2B_SERVICE_SALE, VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.EU_GOODS_PURCHASE)

        /** The return rows each A60 sheet must add up to; a row only some years have is simply absent. */
        val A60_ROWS: Map<A60Sheet, List<String>> =
            mapOf(
                A60Sheet.GOODS_ACQUIRED to listOf("12", "13", "14"),
                A60Sheet.SERVICES_SUPPLIED to listOf("92"),
                A60Sheet.SERVICES_RECEIVED to listOf("18"),
            )

        /** Deductible tax of an intra-Community acquisition of goods (2665 row 69, eÁFA MD69). */
        private const val GOODS_ACQUISITION_DEDUCTION_ROW = "69"

        /** Deductible import VAT the customs authority set (2665 row 70, eÁFA MD70: "kivetéssel"). */
        private const val IMPORT_VAT_ROW = "70"

        /** Input VAT deducted earlier and added back (Áfa tv. 153/C. § (1) a); research_notes/storno-modositas.md). */
        private const val DEDUCTION_REVERSAL_ROW = "31"

        /** The owner's Áfa tv. 135–136. § adjustment (2665 kitöltési útmutató, 35. sor: payable, with its base). */
        private const val CAPITAL_ASSET_ADJUSTMENT_ROW = "35"
        private val PAYABLE_ROWS =
            listOf("05", "06", "07", "12", "13", "14", "18", "27", DEDUCTION_REVERSAL_ROW, CAPITAL_ASSET_ADJUSTMENT_ROW)

        /** The owner's extra deductible VAT on a capital asset (2665 kitöltési útmutató, 75. sor: no base). */
        private const val CAPITAL_ASSET_EXTRA_DEDUCTION_ROW = "75"

        /**
         * Of row 76, the VAT deducted on purchases the owner marked as tárgyi eszköz, with its base (2665
         * kitöltési útmutató, 77. sor); not part of row 76's sum.
         */
        private const val CAPITAL_ASSET_PURCHASE_ROW = "77"
        private val DEDUCTIBLE_ROWS =
            listOf("64", "65", "66", "67", GOODS_ACQUISITION_DEDUCTION_ROW, IMPORT_VAT_ROW, CAPITAL_ASSET_EXTRA_DEDUCTION_ROW)
        private val ALWAYS_SHOWN = setOf("36", "76", "83", "84", "86")
    }
}
