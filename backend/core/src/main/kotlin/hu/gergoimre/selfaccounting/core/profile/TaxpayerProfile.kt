package hu.gergoimre.selfaccounting.core.profile

import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.time.DateRange
import java.math.BigDecimal
import java.time.LocalDate

/** Why contributions are owed on actual income only for a day (no minimum base). */
enum class InsuranceStatus {
    /** Sole trade carried on next to a ≥36 h/week employment (másodállású): actual base only, no minimum. */
    SECONDARY_JOB,

    /** No ≥36 h/week employment (főállású): monthly minimum base applies, pro-rated 1/30 per day. */
    MAIN_JOB,

    /** The EV itself receives táppénz, CSED, GYED etc. (Tbj. 40. § (4)): no minimum base for the day. */
    OWN_BENEFIT,

    /** Szüneteltetés: only a full suspended calendar month is free of the minimum (NAV 03). */
    SUSPENDED,
}

enum class VatStatus {
    /** Áfakörös: normal VAT. */
    STANDARD,

    /** Alanyi adómentes (AAM, Áfa tv. XIII. fejezet). */
    SMALL_BUSINESS_EXEMPT,
}

enum class VatFilingFrequency { MONTHLY, QUARTERLY, ANNUAL }

enum class IncomeTaxRegime {
    /** Átalányadózás: the only regime the engines compute. Others stop the pipeline. */
    ATALANY,
    VALLALKOZOI_SZJA,
    KATA,
}

/** One effective-dated fact about the taxpayer. [range] is inclusive; an open end means "until changed". */
data class Period<out T>(
    val range: DateRange,
    val value: T,
)

/** One business activity with its átalányköltség-hányad and whether it needs a secondary qualification. */
data class Activity(
    val teaor: String,
    val costRatio: BigDecimal,
    val needsSecondaryQualification: Boolean,
)

/**
 * Everything about the taxpayer that changes over time. Each attribute is a list of non-overlapping
 * periods so a mid-year change (losing the second job, moving, entering AAM) is a new period, never
 * an edit of history. Retroactive edits are detected by the app layer and turned into a
 * self-revision proposal.
 */
data class TaxpayerProfile(
    val businessStart: LocalDate,
    val businessEnd: LocalDate?,
    val insurance: List<Period<InsuranceStatus>>,
    val vatStatus: List<Period<VatStatus>>,
    val vatFrequency: List<Period<VatFilingFrequency>>,
    val incomeTaxRegime: List<Period<IncomeTaxRegime>>,
    val activities: List<Period<List<Activity>>>,
    /** HIPA municipality code and rate, effective-dated so a move pro-rates the tax. */
    val localBusinessTax: List<Period<Municipality>>,
    val hasEuVatNumber: List<Period<Boolean>>,
) {
    fun insuranceOn(date: LocalDate): InsuranceStatus? = at(insurance, date)

    fun vatStatusOn(date: LocalDate): VatStatus? = at(vatStatus, date)

    fun vatFrequencyOn(date: LocalDate): VatFilingFrequency? = at(vatFrequency, date)

    fun regimeOn(date: LocalDate): IncomeTaxRegime? = at(incomeTaxRegime, date)

    fun activitiesOn(date: LocalDate): List<Activity>? = at(activities, date)

    fun municipalityOn(date: LocalDate): Municipality? = at(localBusinessTax, date)

    fun hasEuVatNumberOn(date: LocalDate): Boolean = at(hasEuVatNumber, date) ?: false

    fun isActiveOn(date: LocalDate): Boolean = !date.isBefore(businessStart) && (businessEnd == null || !date.isAfter(businessEnd))

    private fun <T> at(
        periods: List<Period<T>>,
        date: LocalDate,
    ): T? = periods.firstOrNull { it.range.contains(date) }?.value

    /** Overlapping periods of the same attribute are a data error: report them instead of picking one. */
    fun validate(): List<Text> =
        buildList {
            fun <T> check(
                template: Template,
                periods: List<Period<T>>,
            ) {
                val sorted = periods.sortedBy { it.range.start }
                sorted.zipWithNext().forEach { (a, b) ->
                    if (a.range.end == null || !a.range.end.isBefore(b.range.start)) {
                        add(template.text("start" to b.range.start, "previousStart" to a.range.start))
                    }
                }
            }
            check(
                Template("profile.overlap.insurance", "insurance: period starting {start} overlaps the one starting {previousStart}"),
                insurance,
            )
            check(
                Template("profile.overlap.vatStatus", "vatStatus: period starting {start} overlaps the one starting {previousStart}"),
                vatStatus,
            )
            check(
                Template("profile.overlap.vatFrequency", "vatFrequency: period starting {start} overlaps the one starting {previousStart}"),
                vatFrequency,
            )
            check(
                Template(
                    "profile.overlap.incomeTaxRegime",
                    "incomeTaxRegime: period starting {start} overlaps the one starting {previousStart}",
                ),
                incomeTaxRegime,
            )
            check(
                Template("profile.overlap.activities", "activities: period starting {start} overlaps the one starting {previousStart}"),
                activities,
            )
            check(
                Template(
                    "profile.overlap.localBusinessTax",
                    "localBusinessTax: period starting {start} overlaps the one starting {previousStart}",
                ),
                localBusinessTax,
            )
            check(
                Template(
                    "profile.overlap.hasEuVatNumber",
                    "hasEuVatNumber: period starting {start} overlaps the one starting {previousStart}",
                ),
                hasEuVatNumber,
            )
        }

    /** [validate]'s findings as blocking PROFILE_OVERLAP issues, which every engine reports first. */
    fun overlapIssues(): List<Issue> =
        validate().map { Template("issue.PROFILE_OVERLAP", "{problem}").issue(blocking = true, "problem" to it) }
}

/** Municipality for HIPA: name, KSH code and the local tax rate (e.g. Budapest 2%). */
data class Municipality(
    val name: String,
    val kshCode: String,
    val hipaRate: BigDecimal,
)
