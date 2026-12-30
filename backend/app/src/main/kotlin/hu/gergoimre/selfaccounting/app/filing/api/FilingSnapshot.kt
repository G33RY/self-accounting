package hu.gergoimre.selfaccounting.app.filing.api

import com.fasterxml.jackson.annotation.JsonInclude
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.MonthContribution
import hu.gergoimre.selfaccounting.core.atalany.QuarterResult
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.hipa.HipaMunicipalityShare
import hu.gergoimre.selfaccounting.core.hipa.HipaResult
import hu.gergoimre.selfaccounting.core.hipa.HipaReturnReason
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import hu.gergoimre.selfaccounting.core.profile.Municipality
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.HipaBand
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.vat.A60Line
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import hu.gergoimre.selfaccounting.core.vat.VatReturnRow
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/*
 * The stored and hashed shape of a filing's engine inputs and results. A filing is a legal record:
 * its stored JSON and its hashes must not change when the engine's types do, so the engine types are
 * mapped to these snapshots, which keep the shape the first filings were stored in: amounts as plain
 * numbers in forints (VAT return rows and balances in thousand forints, as filed), the constructor
 * properties first, then the computed ones alphabetically (Jackson's order for the engine types).
 */

private fun thousands(money: Money): BigDecimal = money.requireCurrency(Forint.HUF).amountInUnitsOf(Forint.THOUSAND)

private fun ofThousands(value: BigDecimal): Money = Money.ofUnits(value, Forint.THOUSAND, Forint.HUF)

data class VatRowSnapshot(
    val code: String,
    val base: BigDecimal,
    val tax: BigDecimal,
) {
    fun toEngine() = VatReturnRow(code, ofThousands(base), ofThousands(tax))

    companion object {
        fun of(row: VatReturnRow) = VatRowSnapshot(row.code, thousands(row.base), thousands(row.tax))
    }
}

data class A60LineSnapshot(
    val sheet: A60Sheet,
    val euVatNumber: String,
    val netHuf: BigDecimal,
) {
    fun toEngine() = A60Line(sheet, euVatNumber, Forint.of(netHuf))

    companion object {
        fun of(line: A60Line) = A60LineSnapshot(line.sheet, line.euVatNumber, line.netHuf.forintAmount())
    }
}

/** [VatPeriodResult] as stored: rows, payable and carry-forward in thousand forints. */
data class VatResultSnapshot(
    val period: DateRange,
    val vatStatus: VatStatus?,
    val rows: Map<String, VatRowSnapshot>,
    val a60: List<A60LineSnapshot>,
    val payable: BigDecimal,
    val carryForward: BigDecimal,
    val returnRequired: Boolean,
    val a60Required: Boolean,
    val exemptStatusBox: Boolean,
    val issues: List<Issue>,
) {
    val isBlocked: Boolean get() = issues.any { it.blocking }

    fun toEngine() =
        VatPeriodResult(
            period,
            vatStatus,
            rows.mapValues { it.value.toEngine() },
            a60.map { it.toEngine() },
            ofThousands(payable),
            ofThousands(carryForward),
            returnRequired,
            a60Required,
            exemptStatusBox,
            issues,
        )

    companion object {
        fun of(r: VatPeriodResult) =
            VatResultSnapshot(
                r.period,
                r.vatStatus,
                r.rows.mapValues { VatRowSnapshot.of(it.value) },
                r.a60.map(A60LineSnapshot::of),
                thousands(r.payable),
                thousands(r.carryForward),
                r.returnRequired,
                r.a60Required,
                r.exemptStatusBox,
                r.issues,
            )
    }
}

/** A VAT engine input line, as hashed. */
data class VatLineSnapshot(
    val id: String,
    val taxPoint: LocalDate,
    val treatment: VatTreatment,
    val netHuf: BigDecimal,
    val rate: BigDecimal,
    val vatHuf: BigDecimal,
    val counterpartyEuVatNumber: String?,
    val deductibleShare: BigDecimal,
    val note: Text?,
    // Left out while false, so the returns stored before the mark existed keep their hash.
    @field:JsonInclude(JsonInclude.Include.NON_DEFAULT)
    val capitalAsset: Boolean = false,
) {
    companion object {
        fun of(l: VatLine) =
            VatLineSnapshot(
                l.id,
                l.taxPoint,
                l.treatment,
                l.netHuf.forintAmount(),
                l.rate,
                l.vatHuf.forintAmount(),
                l.counterpartyEuVatNumber,
                l.deductibleShare,
                l.note,
                l.capitalAsset,
            )
    }
}

/** An átalány revenue item, as hashed. */
data class RevenueItemSnapshot(
    val creditDate: LocalDate,
    val netAmountHuf: BigDecimal,
    val costRatio: BigDecimal,
    val reference: String,
) {
    companion object {
        fun of(i: RevenueItem) = RevenueItemSnapshot(i.creditDate, i.netAmountHuf.forintAmount(), i.costRatio, i.reference)
    }
}

data class MonthContributionSnapshot(
    val month: YearMonth,
    val actualBase: BigDecimal,
    val minimumBase: BigDecimal,
    val base: BigDecimal,
    val socialSecurity: BigDecimal,
    val socialContributionTax: BigDecimal,
) {
    fun toEngine() =
        MonthContribution(
            month,
            Forint.of(actualBase),
            Forint.of(minimumBase),
            Forint.of(base),
            Forint.of(socialSecurity),
            Forint.of(socialContributionTax),
        )

    companion object {
        fun of(m: MonthContribution) =
            MonthContributionSnapshot(
                m.month,
                m.actualBase.forintAmount(),
                m.minimumBase.forintAmount(),
                m.base.forintAmount(),
                m.socialSecurity.forintAmount(),
                m.socialContributionTax.forintAmount(),
            )
    }
}

/** [QuarterResult] as stored, with its two computed totals. */
data class QuarterSnapshot(
    val quarter: Quarter,
    val revenueCumulative: BigDecimal,
    val incomeCumulative: BigDecimal,
    val taxableCumulative: BigDecimal,
    val quarterTaxable: BigDecimal,
    val personalIncomeTaxAdvance: BigDecimal,
    val months: List<MonthContributionSnapshot>,
) {
    val socialContributionTax: BigDecimal get() = months.sumOf { it.socialContributionTax }
    val socialSecurity: BigDecimal get() = months.sumOf { it.socialSecurity }

    fun toEngine() =
        QuarterResult(
            quarter,
            Forint.of(revenueCumulative),
            Forint.of(incomeCumulative),
            Forint.of(taxableCumulative),
            Forint.of(quarterTaxable),
            Forint.of(personalIncomeTaxAdvance),
            months.map { it.toEngine() },
        )

    companion object {
        fun of(q: QuarterResult) =
            QuarterSnapshot(
                q.quarter,
                q.revenueCumulative.forintAmount(),
                q.incomeCumulative.forintAmount(),
                q.taxableCumulative.forintAmount(),
                q.quarterTaxable.forintAmount(),
                q.personalIncomeTaxAdvance.forintAmount(),
                q.months.map(MonthContributionSnapshot::of),
            )
    }
}

data class HipaBandSnapshot(
    val revenueUpTo: BigDecimal,
    val base: BigDecimal,
) {
    fun toEngine() = HipaBand(Forint.of(revenueUpTo), Forint.of(base))

    companion object {
        fun of(b: HipaBand) = HipaBandSnapshot(b.revenueUpTo.forintAmount(), b.base.forintAmount())
    }
}

data class HipaShareSnapshot(
    val municipality: Municipality,
    val liableDays: Int,
    val base: BigDecimal,
    val tax: BigDecimal,
) {
    fun toEngine() = HipaMunicipalityShare(municipality, liableDays, Forint.of(base), Forint.of(tax))

    companion object {
        fun of(s: HipaMunicipalityShare) = HipaShareSnapshot(s.municipality, s.liableDays, s.base.forintAmount(), s.tax.forintAmount())
    }
}

/** [HipaResult] as stored, with its computed figures in Jackson's alphabetical order. */
data class HipaSnapshot(
    val year: Int,
    val liableDays: Int,
    val annualisedRevenue: BigDecimal,
    val band: HipaBandSnapshot?,
    val shares: List<HipaShareSnapshot>,
    val advancePaid: BigDecimal,
    val nextYearAdvance: BigDecimal?,
    val generalMethodForcedNextYear: Boolean,
    val returnReasons: List<HipaReturnReason>,
    val issues: List<Issue>,
    val provisionalInputs: List<String>,
) {
    private val engine: HipaResult get() = toEngine()
    val base: BigDecimal get() = engine.base.forintAmount()
    val isBlocked: Boolean get() = engine.isBlocked
    val payable: BigDecimal get() = engine.payable.forintAmount()
    val refund: BigDecimal get() = engine.refund.forintAmount()
    val returnRequired: Boolean get() = engine.returnRequired
    val tax: BigDecimal get() = engine.tax.forintAmount()

    fun toEngine() =
        HipaResult(
            year,
            liableDays,
            Forint.of(annualisedRevenue),
            band?.toEngine(),
            shares.map { it.toEngine() },
            Forint.of(advancePaid),
            nextYearAdvance?.let(Forint::of),
            generalMethodForcedNextYear,
            returnReasons,
            issues,
            provisionalInputs,
        )

    companion object {
        fun of(h: HipaResult) =
            HipaSnapshot(
                h.year,
                h.liableDays,
                h.annualisedRevenue.forintAmount(),
                h.band?.let(HipaBandSnapshot::of),
                h.shares.map(HipaShareSnapshot::of),
                h.advancePaid.forintAmount(),
                h.nextYearAdvance?.forintAmount(),
                h.generalMethodForcedNextYear,
                h.returnReasons,
                h.issues,
                h.provisionalInputs,
            )
    }
}
