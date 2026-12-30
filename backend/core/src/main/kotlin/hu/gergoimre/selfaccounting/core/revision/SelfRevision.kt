package hu.gergoimre.selfaccounting.core.revision

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.QuarterResult
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import hu.gergoimre.selfaccounting.core.vat.VatReturnRow
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

data class RowChange(
    val code: String,
    val filed: VatReturnRow,
    val recomputed: VatReturnRow,
)

data class A60Change(
    val sheet: A60Sheet,
    val euVatNumber: String,
    val filedNetHuf: Money,
    val recomputedNetHuf: Money,
)

data class VatRevision(
    val period: DateRange,
    val rowChanges: List<RowChange>,
    val a60Changes: List<A60Change>,
    /** Row 84 recomputed − filed, whole thousand forints (in forints); positive means more tax to pay. */
    val deltaPayable: Money,
    /** Row 86 recomputed − filed, whole thousand forints (in forints). */
    val deltaCarryForward: Money,
    val issues: List<Issue>,
) {
    val needsSelfRevision: Boolean get() = rowChanges.isNotEmpty() || a60Changes.isNotEmpty()
}

data class FigureChange(
    val name: String,
    val filed: Money,
    val recomputed: Money,
) {
    val delta: Money get() = recomputed - filed
}

data class QuarterRevision(
    val quarter: Quarter,
    val changes: List<FigureChange>,
    val deltaPersonalIncomeTax: Money,
    val deltaSocialSecurity: Money,
    val deltaSocialContributionTax: Money,
    val issues: List<Issue>,
) {
    val needsSelfRevision: Boolean get() = changes.isNotEmpty()
}

/** Jegybanki alapkamat from [from] until the next period starts, in percent per year (e.g. 6.50). */
data class BaseRatePeriod(
    val from: LocalDate,
    val ratePercent: BigDecimal,
)

/** Whether the self-revised tax was already paid, which caps the surcharge (Art. 212. § (2)–(3)). */
enum class PaymentSituation {
    /** The extra tax is paid with the self-revision: no cap. */
    UNPAID,

    /** Paid in full at the original due date or by an earlier self-revision: capped at 5 000 Ft (212. § (2)). */
    PAID_IN_FULL,

    /** Declared and paid in a later return: capped at the késedelmi pótlék between the two returns (212. § (3)). */
    DECLARED_IN_LATER_RETURN,
}

/** [basis] says how [amount] was computed (or why it was not), shown to the owner. */
data class Surcharge(
    val amount: Money?,
    val days: Long,
    val basis: Text,
    val issues: List<Issue>,
)

/**
 * Compares a filing as stored with a recomputation of the same period. Any difference is a blocking
 * "önellenőrzés kell" issue: a filed return is never corrected silently. The önellenőrzési pótlék is
 * computed from Art. 211–212. § (njt.hu, time state 2026-12-01).
 */
object SelfRevision {
    /** Art. 56. § (3): only a correction of more than 1 000 Ft may be self-revised. */
    private val THRESHOLD_HUF = Forint.of(1_000)

    fun diffVat(
        filed: VatPeriodResult,
        recomputed: VatPeriodResult,
    ): VatRevision {
        require(filed.period == recomputed.period) { "Comparing ${filed.period} with ${recomputed.period}" }
        val codes = (filed.rows.keys + recomputed.rows.keys).sorted()
        val rowChanges =
            codes
                .map { RowChange(it, filed.row(it), recomputed.row(it)) }
                .filter { it.filed.base.compareTo(it.recomputed.base) != 0 || it.filed.tax.compareTo(it.recomputed.tax) != 0 }
        val filedA60 = filed.a60.associate { (it.sheet to it.euVatNumber) to it.netHuf }
        val recomputedA60 = recomputed.a60.associate { (it.sheet to it.euVatNumber) to it.netHuf }
        val a60Changes =
            (filedA60.keys + recomputedA60.keys)
                .map { key ->
                    A60Change(key.first, key.second, filedA60[key] ?: Forint.ZERO, recomputedA60[key] ?: Forint.ZERO)
                }.filter { it.filedNetHuf.compareTo(it.recomputedNetHuf) != 0 }
                .sortedWith(compareBy({ it.sheet }, { it.euVatNumber }))
        val deltaPayable = recomputed.payable - filed.payable
        val deltaCarryForward = recomputed.carryForward - filed.carryForward

        val issues =
            if (rowChanges.isEmpty() && a60Changes.isEmpty()) {
                emptyList()
            } else {
                vatRevisionIssues(
                    "${filed.period.start}..${filed.period.end}",
                    rowChanges,
                    a60Changes.size,
                    deltaPayable,
                    deltaCarryForward,
                )
            }
        return VatRevision(filed.period, rowChanges, a60Changes, deltaPayable, deltaCarryForward, issues)
    }

    private fun vatRevisionIssues(
        period: String,
        rowChanges: List<RowChange>,
        a60Lines: Int,
        deltaPayable: Money,
        deltaCarryForward: Money,
    ): List<Issue> {
        val issues = mutableListOf<Issue>()
        val deltas =
            listOf<Pair<String, Any>>(
                "period" to period,
                "a60Lines" to a60Lines,
                "deltaPayable" to deltaPayable.amountInUnitsOf(Forint.THOUSAND),
                "deltaCarryForward" to deltaCarryForward.amountInUnitsOf(Forint.THOUSAND),
            )
        issues +=
            if (rowChanges.isEmpty()) {
                Template(
                    "issue.SELF_REVISION_NEEDED.vatA60Only",
                    "The filed VAT return for {period} differs from the recomputation (rows: none; A60 lines: {a60Lines}); " +
                        "payable changes by {deltaPayable#thousandHuf}, " +
                        "carried-forward claim by {deltaCarryForward#thousandHuf}: self-revision needed",
                ).issue(blocking = true, deltas)
            } else {
                Template(
                    "issue.SELF_REVISION_NEEDED.vat",
                    "The filed VAT return for {period} differs from the recomputation (rows: {rows}; A60 lines: {a60Lines}); " +
                        "payable changes by {deltaPayable#thousandHuf}, " +
                        "carried-forward claim by {deltaCarryForward#thousandHuf}: self-revision needed",
                ).issue(
                    blocking = true,
                    deltas +
                        (
                            "rows" to
                                rowChanges.joinToString {
                                    "${it.code}: ${thousands(it.filed.base)}/${thousands(it.filed.tax)} → " +
                                        "${thousands(it.recomputed.base)}/${thousands(it.recomputed.tax)}"
                                }
                        ),
                )
            }
        thresholdNote(deltaPayable, "VAT", period)?.let(issues::add)
        if (!deltaPayable.isPositive && !deltaCarryForward.isNegative && rowChanges.all { it.code in DEDUCTION_SIDE_ROWS }) {
            issues +=
                Template(
                    "issue.DEDUCTION_MAY_BE_DEFERRED",
                    "Only the deductible side of {period} grew: " +
                        "the input VAT may instead be deducted in the current or next period without self-revision " +
                        "(VAT Act § 153/A, NAV information booklet 14, p. 25)",
                ).issue(blocking = false, "period" to period)
        }
        return issues
    }

    fun diffQuarter(
        filed: QuarterResult,
        recomputed: QuarterResult,
    ): QuarterRevision {
        require(filed.quarter == recomputed.quarter) { "Comparing ${filed.quarter} with ${recomputed.quarter}" }
        val figures =
            buildList {
                add(FigureChange("revenueCumulative", filed.revenueCumulative, recomputed.revenueCumulative))
                add(FigureChange("incomeCumulative", filed.incomeCumulative, recomputed.incomeCumulative))
                add(FigureChange("taxableCumulative", filed.taxableCumulative, recomputed.taxableCumulative))
                add(FigureChange("quarterTaxable", filed.quarterTaxable, recomputed.quarterTaxable))
                add(FigureChange("personalIncomeTaxAdvance", filed.personalIncomeTaxAdvance, recomputed.personalIncomeTaxAdvance))
                val recomputedMonths = recomputed.months.associateBy { it.month }
                for (month in filed.months) {
                    val other = recomputedMonths[month.month]
                    add(FigureChange("${month.month} base", month.base, other?.base ?: Forint.ZERO))
                    add(FigureChange("${month.month} socialSecurity", month.socialSecurity, other?.socialSecurity ?: Forint.ZERO))
                    add(
                        FigureChange(
                            "${month.month} socialContributionTax",
                            month.socialContributionTax,
                            other?.socialContributionTax ?: Forint.ZERO,
                        ),
                    )
                }
            }
        val changes = figures.filter { !it.delta.isZero }
        val deltaSzja = recomputed.personalIncomeTaxAdvance - filed.personalIncomeTaxAdvance
        val deltaTb = recomputed.socialSecurity - filed.socialSecurity
        val deltaSzocho = recomputed.socialContributionTax - filed.socialContributionTax
        val issues = mutableListOf<Issue>()
        if (changes.isNotEmpty()) {
            issues +=
                Template(
                    "issue.SELF_REVISION_NEEDED.quarter",
                    "The filed {quarter} figures differ from the recomputation ({changes}); " +
                        "personal income tax (SZJA) {deltaSzja#huf}, social security (TB) {deltaTb#huf}, " +
                        "social contribution tax (szocho) {deltaSzocho#huf}: self-revision needed",
                ).issue(
                    blocking = true,
                    "quarter" to filed.quarter,
                    "changes" to changes.joinToString { "${it.name}: ${it.filed.amount} → ${it.recomputed.amount}" },
                    "deltaSzja" to signed(deltaSzja),
                    "deltaTb" to signed(deltaTb),
                    "deltaSzocho" to signed(deltaSzocho),
                )
            // Art. 211. § (2): per tax, so the threshold and the surcharge apply to each tax separately.
            listOf("SZJA" to deltaSzja, "TB" to deltaTb, "szocho" to deltaSzocho).forEach { (tax, delta) ->
                thresholdNote(delta, tax, filed.quarter.toString())?.let(issues::add)
            }
        }
        return QuarterRevision(filed.quarter, changes, deltaSzja, deltaTb, deltaSzocho, issues)
    }

    /**
     * Önellenőrzési pótlék for one tax: for each calendar day of delay, the jegybanki alapkamat in force
     * that day ÷ 365 (Art. 212. § (1)), the daily rate in percent cut to three decimals (212. § (1b) →
     * 209. § (2)); one and a half times for a repeated self-revision of the same return (212. § (1a)).
     * Nothing is due for a correction in the taxpayer's favour (57. § (3)).
     *
     * The days run from the day after the original due date to the day of the self-revision, by
     * analogy with késedelmi pótlék (Art. 206. § (1)); Art. 212 does not state the first day itself.
     */
    fun surcharge(
        taxIncreaseHuf: Money,
        originalDueDate: LocalDate,
        revisionDate: LocalDate,
        baseRates: List<BaseRatePeriod>,
        repeated: Boolean,
        situation: PaymentSituation,
    ): Surcharge {
        taxIncreaseHuf.requireCurrency(Forint.HUF)
        if (!taxIncreaseHuf.isPositive) {
            return Surcharge(
                Forint.ZERO,
                0,
                Template(
                    "surcharge.basis.inFavour",
                    "correction in the taxpayer's favour: no " +
                        "surcharge (Tax Procedure Act § 57 (3))",
                ).text(),
                emptyList(),
            )
        }
        if (situation == PaymentSituation.DECLARED_IN_LATER_RETURN) {
            return Surcharge(
                null,
                0,
                Template("surcharge.basis.laterReturnCap", "Tax Procedure Act § 212 (3) cap").text(),
                listOf(
                    Template(
                        "issue.SURCHARGE_NOT_COMPUTED",
                        "The tax was declared in a later return: " +
                            "the surcharge is capped at the late-payment surcharge between the two " +
                            "returns (Tax Procedure Act § 212 (3)), " +
                            "which this app does not compute",
                    ).issue(blocking = true),
                ),
            )
        }
        val sortedRates = baseRates.sortedBy { it.from }
        val delayDays = generateSequence(originalDueDate.plusDays(1)) { it.plusDays(1) }.takeWhile { !it.isAfter(revisionDate) }.toList()
        val rates = delayDays.map { day -> sortedRates.lastOrNull { !it.from.isAfter(day) } ?: return baseRateMissing(day) }
        var total = Forint.ZERO
        for (rate in rates) {
            val dailyPercent = rate.ratePercent.divide(BigDecimal(DAYS_PER_YEAR), DAILY_RATE_DECIMALS, RoundingMode.DOWN)
            total += taxIncreaseHuf * dailyPercent.movePointLeft(2)
        }
        if (repeated) total = total * BigDecimal("1.5")
        val computed = total.toWholeForint()
        val capped = situation == PaymentSituation.PAID_IN_FULL && computed > CAP_WHEN_PAID
        val days = rates.size.toLong()
        return Surcharge(if (capped) CAP_WHEN_PAID else computed, days, surchargeBasis(repeated, capped).text("days" to days), emptyList())
    }

    private fun baseRateMissing(day: LocalDate): Surcharge =
        Surcharge(
            null,
            0,
            Template("surcharge.basis.baseRate", "Tax Procedure Act § 212 (1)").text(),
            listOf(
                Template("issue.BASE_RATE_MISSING", "No jegybanki alapkamat known for {date}: add the MNB base-rate history")
                    .issue(blocking = true, "date" to day),
            ),
        )

    private fun surchargeBasis(
        repeated: Boolean,
        capped: Boolean,
    ): Template =
        when {
            repeated && capped -> {
                Template(
                    "surcharge.basis.computedRepeatedCapped",
                    "Tax Procedure Act §§ 211–212: {days} {days|day|days}, base rate ÷ 365 cut to 3 decimals, " +
                        "×1.5 repeated self-revision (§ 212 (1a)), " +
                        "capped at HUF 5,000 because the tax was paid in full (§ 212 (2))",
                )
            }

            repeated -> {
                Template(
                    "surcharge.basis.computedRepeated",
                    "Tax Procedure Act §§ 211–212: {days} {days|day|days}, base rate ÷ 365 cut to 3 " +
                        "decimals, ×1.5 repeated self-revision (§ 212 (1a))",
                )
            }

            capped -> {
                Template(
                    "surcharge.basis.computedCapped",
                    "Tax Procedure Act §§ 211–212: {days} {days|day|days}, base rate ÷ 365 cut to 3 decimals, " +
                        "capped at HUF 5,000 because the tax was paid in full (§ 212 (2))",
                )
            }

            else -> {
                Template(
                    "surcharge.basis.computed",
                    "Tax Procedure Act §§ 211–212: {days} " +
                        "{days|day|days}, base rate ÷ 365 cut to 3 decimals",
                )
            }
        }

    private val CAP_WHEN_PAID = Forint.of(5_000)

    /** Art. 212. § (1): the base rate is divided by 365 in every year. */
    private const val DAYS_PER_YEAR = 365

    /** Art. 212. § (1b) → 209. § (2): the daily rate in percent is cut to three decimals. */
    private const val DAILY_RATE_DECIMALS = 3
    private val DEDUCTION_SIDE_ROWS = setOf("64", "65", "66", "67", "70", "76", "83", "84", "86")

    /** [tax] is the tax's short name (VAT, SZJA, TB, szocho) and [period] the period it is due for. */
    private fun thresholdNote(
        deltaHuf: Money,
        tax: String,
        period: String,
    ): Issue? =
        if (!deltaHuf.isZero && deltaHuf.abs() <= THRESHOLD_HUF) {
            Template(
                "issue.BELOW_SELF_REVISION_THRESHOLD",
                "{tax} {period}: the tax changes by {delta#huf}, not more than HUF 1,000, " +
                    "so it cannot be corrected by self-revision (Tax Procedure Act § 56 (3))",
            ).issue(blocking = false, "tax" to tax, "period" to period, "delta" to deltaHuf.abs())
        } else {
            null
        }

    private fun signed(value: Money): String = if (value.isPositive) "+${value.amount}" else value.amount.toPlainString()

    private fun thousands(value: Money): BigDecimal = value.amountInUnitsOf(Forint.THOUSAND)
}
