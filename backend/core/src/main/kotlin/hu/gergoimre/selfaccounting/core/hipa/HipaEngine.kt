package hu.gergoimre.selfaccounting.core.hipa

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import hu.gergoimre.selfaccounting.core.profile.InsuranceStatus
import hu.gergoimre.selfaccounting.core.profile.Municipality
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.rules.HipaBand
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.lastDayOfYear
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.Year

/** How the local business tax base is set. Only the banded method (Htv. 39/A. §) is computed. */
enum class HipaMethod {
    /** Kisvállalkozói sávos adóalap, Htv. 39/A. §. */
    BANDED,

    /** Általános adóalap, Htv. 39. §: not supported, the year goes to an accountant. */
    GENERAL,
}

/**
 * One year's HIPA input. [revenue] is the Szja tv. revenue of the year (for an átalányadózó the
 * átalány revenue, e.g. `AtalanyYearResult.revenueTotal`), as Htv. 39/A. § (2) last sentence requires.
 */
data class HipaInput(
    val year: Int,
    val revenue: Money,
    val method: HipaMethod,
    /** Advance already paid for this year (Htv. 39/A. § (9)); 0 in the first year. */
    val advancePaid: Money,
    /** Whether the owner wants an overpaid advance back, which needs a return (39/A. § (8)). */
    val refundRequested: Boolean,
)

/** The tax owed to one municipality for the days the business was liable there. */
data class HipaMunicipalityShare(
    val municipality: Municipality,
    val liableDays: Int,
    val base: Money,
    val tax: Money,
)

enum class HipaReturnReason {
    /** Jogelőd nélkül kezdő: the banded method is chosen in the first year's return (39/A. § (4) a)). */
    FIRST_YEAR_METHOD_CHOICE,

    /** The tax exceeds the advance paid (39/A. § (8)). */
    TAX_EXCEEDS_ADVANCE,

    /** The advance exceeds the tax and the owner asked for the difference back (39/A. § (8)). */
    REFUND_REQUESTED,
}

data class HipaResult(
    val year: Int,
    val liableDays: Int,
    /** Revenue projected to 12 months by days, which picks the band (39/A. § (1)–(2)). */
    val annualisedRevenue: Money,
    val band: HipaBand?,
    val shares: List<HipaMunicipalityShare>,
    val advancePaid: Money,
    /** Advance for the next year: equal to this year's tax (39/A. § (9)); null when that rule does not apply. */
    val nextYearAdvance: Money?,
    /** Revenue above the banded limit forces the general method for this year and the next (39/A. § (5)). */
    val generalMethodForcedNextYear: Boolean,
    val returnReasons: List<HipaReturnReason>,
    val issues: List<Issue>,
    val provisionalInputs: List<String>,
) {
    val base: Money get() = shares.map { it.base }.sum(Forint.HUF)
    val tax: Money get() = shares.map { it.tax }.sum(Forint.HUF)
    val returnRequired: Boolean get() = returnReasons.isNotEmpty()
    val payable: Money get() = maxOf(Forint.ZERO, tax - advancePaid)

    /** Overpaid advance that is refunded; without a refund request it settles the tax (39/A. § (8)). */
    val refund: Money get() = if (HipaReturnReason.REFUND_REQUESTED in returnReasons) advancePaid - tax else Forint.ZERO

    val isBlocked: Boolean get() = issues.any { it.blocking }
}

/**
 * Helyi iparűzési adó with the kisvállalkozói sávos adóalap (Htv. 39/A. §, text checked on Jogtár on
 * 2026-12-27):
 * - the band is chosen by the year's revenue projected to 12 months by days (39/A. § (1)–(2));
 * - in a tax year shorter than 12 months the base is pro-rated by the days of tax liability (39/A. § (3));
 * - no local exemption or reduction applies to a banded taxpayer (39/A. § (11)).
 *
 * Rounding: the Htv. sets none. Base and tax are rounded to whole forints half-up, because the HIPAK
 * return takes forint amounts. For the 2026 June-start golden case both orders give 29 315 Ft.
 */
class HipaEngine(
    private val ruleBook: RuleBook,
) {
    fun compute(
        profile: TaxpayerProfile,
        input: HipaInput,
    ): HipaResult {
        input.revenue.requireCurrency(Forint.HUF)
        input.advancePaid.requireCurrency(Forint.HUF)
        val rules = ruleBook.forYear(input.year)
        val issues = mutableListOf<Issue>()
        issues += profile.overlapIssues()

        val yearLength = Year.of(input.year).length()
        val activeDays = days(LocalDate.of(input.year, 1, 1), lastDayOfYear(input.year)).filter(profile::isActiveOn)
        val liableDays = activeDays.size

        if (input.method == HipaMethod.GENERAL) issues += generalMethodUnsupported()
        if (liableDays == 0) return notLiable(input, issues, rules.provisionalInputs())

        issues += suspensionIssues(profile, activeDays, input.year)
        val annualised = annualise(input.revenue, liableDays, yearLength)
        val band =
            rules.hipaBands.value
                .sortedBy { it.revenueUpTo }
                .firstOrNull { annualised <= it.revenueUpTo }
        val forcedGeneral = band == null
        if (forcedGeneral) issues += bandedLimitExceeded(annualised, input.year)

        val byMunicipality = activeDays.groupBy { profile.municipalityOn(it) }
        issues += municipalityIssues(byMunicipality)
        val located = byMunicipality.mapNotNull { (municipality, days) -> municipality?.let { it to days } }.toMap()

        val shares = if (band == null || input.method == HipaMethod.GENERAL) emptyList() else shares(band, located, yearLength)
        val tax = shares.map { it.tax }.sum(Forint.HUF)

        return HipaResult(
            year = input.year,
            liableDays = liableDays,
            annualisedRevenue = annualised,
            band = band,
            shares = shares,
            advancePaid = input.advancePaid,
            nextYearAdvance = if (forcedGeneral || input.method == HipaMethod.GENERAL) null else tax,
            generalMethodForcedNextYear = forcedGeneral,
            returnReasons = returnReasons(profile, input, tax),
            issues = issues,
            provisionalInputs = rules.provisionalInputs(),
        )
    }

    private fun generalMethodUnsupported(): Issue =
        Template(
            "issue.HIPA_GENERAL_METHOD_UNSUPPORTED",
            "The local business tax (HIPA) must be computed with the general method (Local Tax Act § 39); " +
                "this app does not compute it, an accountant is needed",
        ).issue(blocking = true)

    private fun notLiable(
        input: HipaInput,
        issues: List<Issue>,
        provisionalInputs: List<String>,
    ): HipaResult =
        HipaResult(
            input.year,
            0,
            Forint.ZERO,
            null,
            emptyList(),
            input.advancePaid,
            Forint.ZERO,
            false,
            emptyList(),
            issues,
            provisionalInputs,
        )

    private fun suspensionIssues(
        profile: TaxpayerProfile,
        activeDays: List<LocalDate>,
        year: Int,
    ): List<Issue> {
        val suspended = activeDays.filter { profile.insuranceOn(it) == InsuranceStatus.SUSPENDED }
        if (suspended.isEmpty()) return emptyList()
        return listOf(
            Template(
                "issue.HIPA_SUSPENSION_DAYS",
                "{days} suspended {days|day|days} in {year}: counted as days of tax liability, " +
                    "which the Local Tax Act does not settle clearly; check",
            ).issue(blocking = false, "days" to suspended.size, "year" to year),
        )
    }

    /** The revenue projected to a full year by days (39/A. § (1)–(2)). */
    private fun annualise(
        revenue: Money,
        liableDays: Int,
        yearLength: Int,
    ): Money =
        if (liableDays == yearLength) {
            revenue
        } else {
            (revenue * yearLength).div(liableDays, 2, RoundingMode.HALF_UP)
        }

    private fun bandedLimitExceeded(
        annualised: Money,
        year: Int,
    ): Issue =
        Template(
            "issue.HIPA_BANDED_LIMIT_EXCEEDED",
            "The annualised revenue ({annualised#huf}) exceeds the banded local business tax (HIPA) limit: " +
                "the general method is mandatory for {year} and the next year " +
                "(Local Tax Act § 39/A (5)), which this app does not compute",
        ).issue(blocking = true, "annualised" to annualised, "year" to year)

    private fun municipalityIssues(byMunicipality: Map<Municipality?, List<LocalDate>>): List<Issue> =
        buildList {
            byMunicipality[null]?.let { missing ->
                add(
                    Template("issue.MUNICIPALITY_MISSING", "No local business tax (HIPA) municipality recorded for {from}..{to}")
                        .issue(blocking = true, "from" to missing.first(), "to" to missing.last()),
                )
            }
            if (byMunicipality.keys.count { it != null } > 1) {
                add(
                    Template(
                        "issue.HIPA_MUNICIPALITY_SPLIT",
                        "The registered seat moved during the year: " +
                            "the banded base was split between the municipalities by the days spent in each " +
                            "(a reading of Local Tax Act § 39/A (2)–(3)); agree this with the municipalities",
                    ).issue(blocking = false),
                )
            }
        }

    private fun shares(
        band: HipaBand,
        located: Map<Municipality, List<LocalDate>>,
        yearLength: Int,
    ): List<HipaMunicipalityShare> =
        located.map { (municipality, daysThere) ->
            // A part year's base: two roundings on purpose, ten digits, then whole forints (kept as found, review D8).
            val base =
                if (daysThere.size == yearLength) {
                    band.base
                } else {
                    (band.base * daysThere.size).div(yearLength, PART_YEAR_BASE_SCALE, RoundingMode.HALF_UP).toWholeForint()
                }
            HipaMunicipalityShare(municipality, daysThere.size, base, (base * municipality.hipaRate).toWholeForint())
        }

    private fun returnReasons(
        profile: TaxpayerProfile,
        input: HipaInput,
        tax: Money,
    ): List<HipaReturnReason> =
        buildList {
            // An EV starts without a legal predecessor, so its first business year is the year it
            // must declare the banded method in (Htv. 39/A. § (4) a)).
            if (profile.businessStart.year == input.year) add(HipaReturnReason.FIRST_YEAR_METHOD_CHOICE)
            if (tax > input.advancePaid) add(HipaReturnReason.TAX_EXCEEDS_ADVANCE)
            if (input.advancePaid > tax && input.refundRequested) add(HipaReturnReason.REFUND_REQUESTED)
        }

    private fun days(
        from: LocalDate,
        to: LocalDate,
    ): List<LocalDate> = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()

    private companion object {
        /** Decimal places of a part year's base before it is rounded to whole forints. */
        const val PART_YEAR_BASE_SCALE = 10
    }
}
