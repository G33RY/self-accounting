package hu.gergoimre.selfaccounting.core.yearchange

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.TextList
import hu.gergoimre.selfaccounting.core.calendar.adjective
import hu.gergoimre.selfaccounting.core.hipa.HipaEngine
import hu.gergoimre.selfaccounting.core.hipa.HipaInput
import hu.gergoimre.selfaccounting.core.hipa.HipaMethod
import hu.gergoimre.selfaccounting.core.hipa.HipaResult
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.Sourced
import hu.gergoimre.selfaccounting.core.rules.TaxYearRules
import hu.gergoimre.selfaccounting.core.time.lastDayOfYear
import java.math.BigDecimal
import java.time.LocalDate

enum class CheckStatus {
    /** Nothing to do. */
    OK,

    /** The owner has to confirm, decide or change something; work can go on meanwhile. */
    ACTION,

    /** Filings for the year cannot be trusted until this is resolved. */
    BLOCKED,
}

/** One checklist item; [message] is shown to the owner, [source] is the legal citation behind it. */
data class YearChangeCheck(
    val code: String,
    val status: CheckStatus,
    val message: Text,
    val source: String?,
)

data class YearChangeChecklist(
    val targetYear: Int,
    val checks: List<YearChangeCheck>,
) {
    val status: CheckStatus get() = checks.maxOfOrNull { it.status } ?: CheckStatus.OK

    fun check(code: String): YearChangeCheck = checks.single { it.code == code }
}

/**
 * What the checks need beyond the profile and the rule book. Missing figures turn the check that
 * needs them into an action, never into a silent default.
 */
data class YearChangeInput(
    /** VAT figures by year; the year two before the target decides its frequency. */
    val vatFigures: List<VatYearFigures> = emptyList(),
    /** Szja tv. revenue of the year before the target, for the HIPA band (Htv. 39/A. § (2)). */
    val previousYearRevenue: Money? = null,
    /** Domestic supplies (Áfa tv. 2. § a), without the 188. § (3) items) in the year before the target. */
    val previousYearDomesticSupplies: Money? = null,
    /** Year in which alanyi adómentesség last ended by exceeding the limit (Áfa tv. 191. § (1) c)). */
    val lastForcedAamExitYear: Int? = null,
)

/**
 * The January checklist for [YearChangeChecklistBuilder.build]'s target year. Checks:
 * - the rule book exists and its key figures are confirmed (minimum wage decree, swap-day decree,
 *   cost ratios, everything else);
 * - the VAT frequency matches what Art. 2. melléklet I. B) 3.1 gives;
 * - the banded HIPA method stays available (Htv. 39/A. § (5));
 * - the alanyi adómentesség choice and its deadline (Áfa tv. 188., 191–192. §);
 * - the eÁFA mandate and the ÁNYK phase-out (informational).
 */
class YearChangeChecklistBuilder(
    private val ruleBook: RuleBook,
) {
    private val hipaEngine = HipaEngine(ruleBook)

    fun build(
        profile: TaxpayerProfile,
        targetYear: Int,
        today: LocalDate,
        input: YearChangeInput,
    ): YearChangeChecklist {
        val rules = if (ruleBook.has(targetYear)) ruleBook.forYear(targetYear) else null
        val checks =
            buildList {
                addAll(ruleBookChecks(targetYear, rules))
                add(profileCoverage(profile, targetYear))
                add(vatFrequency(profile, targetYear, rules, input))
                add(hipaBand(profile, targetYear, input))
                add(vatExemption(profile, targetYear, today, rules, input))
                add(electronicFiling(profile, targetYear))
            }
        return YearChangeChecklist(targetYear, checks)
    }

    private fun ruleBookChecks(
        year: Int,
        rules: TaxYearRules?,
    ): List<YearChangeCheck> {
        if (rules == null) {
            return listOf(
                YearChangeCheck(
                    "RULE_BOOK_PRESENT",
                    CheckStatus.BLOCKED,
                    Template("yearChange.RULE_BOOK_PRESENT.missing", "No rule book for {year}: the calculations of {year} cannot run")
                        .text("year" to year),
                    null,
                ),
            )
        }

        fun confirm(
            code: String,
            what: Text,
            vararg values: Sourced<*>,
        ): YearChangeCheck {
            val open = values.filter { it.isProvisional }
            return if (open.isEmpty()) {
                YearChangeCheck(
                    code,
                    CheckStatus.OK,
                    Template("yearChange.confirmed", "{what}: final").text("what" to what),
                    values.joinToString("; ") { it.source },
                )
            } else {
                YearChangeCheck(
                    code,
                    CheckStatus.ACTION,
                    Template("yearChange.notConfirmed", "{what}: not final yet; confirm it in the rule book once the source is published")
                        .text("what" to what),
                    open.joinToString("; ") { it.source },
                )
            }
        }
        val calendar = rules.workCalendar
        val covered = setOf("minimumWage", "guaranteedMinimumWage", "costRatios")
        val others = rules.provisionalInputs().filterNot { entry -> covered.any { entry.startsWith("$it ") } }
        return listOf(
            YearChangeCheck(
                "RULE_BOOK_PRESENT",
                CheckStatus.OK,
                Template("yearChange.RULE_BOOK_PRESENT.ok", "There is a rule book for {year}").text("year" to year),
                null,
            ),
            confirm(
                "MINIMUM_WAGE_CONFIRMED",
                Template("yearChange.what.minimumWage", "{year} minimum wage and guaranteed wage minimum").text("year" to year),
                rules.minimumWage,
                rules.guaranteedMinimumWage,
            ),
            confirm(
                "WORK_CALENDAR_CONFIRMED",
                Template("yearChange.what.workCalendar", "{year} public holidays and working-day swaps").text("year" to year),
                calendar.fixedHolidays,
                calendar.extraRestDays,
                calendar.workingSaturdays,
            ),
            confirm(
                "COST_RATIOS_CONFIRMED",
                Template("yearChange.what.costRatios", "{year} flat-rate cost ratios").text("year" to year),
                rules.costRatios,
            ),
            if (others.isEmpty()) {
                YearChangeCheck(
                    "OTHER_RULES_CONFIRMED",
                    CheckStatus.OK,
                    Template("yearChange.OTHER_RULES_CONFIRMED.ok", "The other rules of {year} are final").text("year" to year),
                    null,
                )
            } else {
                YearChangeCheck(
                    "OTHER_RULES_CONFIRMED",
                    CheckStatus.ACTION,
                    Template("yearChange.OTHER_RULES_CONFIRMED.open", "Rules of {year} not final yet: {rules}")
                        .text("year" to year, "rules" to others.joinToString("; ")),
                    null,
                )
            },
        )
    }

    private fun profileCoverage(
        profile: TaxpayerProfile,
        year: Int,
    ): YearChangeCheck {
        val day = LocalDate.of(year, 1, 1)
        val code = "PROFILE_COVERS_YEAR"
        if (!profile.isActiveOn(day)) {
            return YearChangeCheck(
                code,
                CheckStatus.OK,
                Template(
                    "yearChange.PROFILE_COVERS_YEAR.inactive",
                    "The business is not operating on {date}, there is nothing to carry over",
                ).text("date" to day),
                null,
            )
        }
        val missing =
            buildList {
                if (profile.insuranceOn(day) == null) add(Template("profile.attribute.insurance", "insurance status").text())
                if (profile.vatStatusOn(day) == null) add(Template("profile.attribute.vatStatus", "VAT status").text())
                if (profile.vatStatusOn(day) == VatStatus.STANDARD && profile.vatFrequencyOn(day) == null) {
                    add(Template("profile.attribute.vatFrequency", "VAT filing frequency").text())
                }
                if (profile.regimeOn(day) == null) add(Template("profile.attribute.regime", "Personal income tax (SZJA) regime").text())
                if (profile.activitiesOn(day).isNullOrEmpty()) add(Template("profile.attribute.activity", "activity").text())
                if (profile.municipalityOn(day) == null) {
                    add(Template("profile.attribute.municipality", "Local business tax (HIPA) municipality").text())
                }
            }
        return if (missing.isEmpty()) {
            YearChangeCheck(
                code,
                CheckStatus.OK,
                Template("yearChange.PROFILE_COVERS_YEAR.ok", "The profile has every attribute for {date}").text("date" to day),
                null,
            )
        } else {
            YearChangeCheck(
                code,
                CheckStatus.BLOCKED,
                Template("yearChange.PROFILE_COVERS_YEAR.missing", "Missing from the profile for {date}: {missing}")
                    .text("date" to day, "missing" to TextList(missing)),
                null,
            )
        }
    }

    private fun vatFrequency(
        profile: TaxpayerProfile,
        year: Int,
        rules: TaxYearRules?,
        input: YearChangeInput,
    ): YearChangeCheck {
        val day = LocalDate.of(year, 1, 1)
        val code = "VAT_FREQUENCY"
        return when (profile.vatStatusOn(day)) {
            null -> {
                YearChangeCheck(
                    code,
                    CheckStatus.BLOCKED,
                    Template("yearChange.VAT_FREQUENCY.noStatus", "No VAT status for {date}").text("date" to day),
                    null,
                )
            }

            VatStatus.SMALL_BUSINESS_EXEMPT -> {
                YearChangeCheck(
                    code,
                    CheckStatus.OK,
                    Template(
                        "yearChange.VAT_FREQUENCY.exempt",
                        "Small business VAT exemption: a return is filed only for self-assessed VAT or an EU transaction, and then monthly",
                    ).text(),
                    "Art. 2. melléklet I. B) 3.4",
                )
            }

            VatStatus.STANDARD -> {
                if (rules == null) {
                    YearChangeCheck(
                        code,
                        CheckStatus.BLOCKED,
                        Template("yearChange.VAT_FREQUENCY.noRules", "No rule book for {year} with the frequency thresholds")
                            .text("year" to year),
                        null,
                    )
                } else {
                    standardVatFrequency(profile, year, rules, input)
                }
            }
        }
    }

    private fun standardVatFrequency(
        profile: TaxpayerProfile,
        year: Int,
        rules: TaxYearRules,
        input: YearChangeInput,
    ): YearChangeCheck {
        val day = LocalDate.of(year, 1, 1)
        val decision =
            VatFrequencyRules.forYear(
                targetYear = year,
                rules = rules,
                registrationYear = profile.businessStart.year,
                secondPreceding = input.vatFigures.firstOrNull { it.year == year - 2 },
                hasEuVatNumber = profile.hasEuVatNumberOn(day),
            )
        val expected =
            decision.frequency
                ?: return YearChangeCheck(
                    "VAT_FREQUENCY",
                    CheckStatus.BLOCKED,
                    Template("yearChange.VAT_FREQUENCY.undecided", "{reason}: the frequency for {year} cannot be determined")
                        .text("reason" to decision.reason, "year" to year),
                    decision.citation,
                )
        return recordedFrequency(profile.vatFrequencyOn(day), expected, decision, year, day)
    }

    private fun recordedFrequency(
        recorded: VatFilingFrequency?,
        expected: VatFilingFrequency,
        decision: FrequencyDecision,
        year: Int,
        day: LocalDate,
    ): YearChangeCheck {
        val code = "VAT_FREQUENCY"
        val params = listOf<Pair<String, Any>>("expected" to expected.adjective(), "reason" to decision.reason, "date" to day)
        return when (recorded) {
            expected -> {
                YearChangeCheck(
                    code,
                    CheckStatus.OK,
                    Template("yearChange.VAT_FREQUENCY.ok", "In {year}: a {frequency} VAT filer. {reason}")
                        .text("year" to year, "frequency" to expected.adjective(), "reason" to decision.reason),
                    decision.citation,
                )
            }

            null -> {
                YearChangeCheck(
                    code,
                    CheckStatus.ACTION,
                    Template(
                        "yearChange.VAT_FREQUENCY.notRecorded",
                        "The profile has no frequency, the rule requires {expected}. {reason}. " +
                            "Check it in ONYA and record it in the profile from {date}",
                    ).text(params),
                    decision.citation,
                )
            }

            else -> {
                YearChangeCheck(
                    code,
                    CheckStatus.ACTION,
                    Template(
                        "yearChange.VAT_FREQUENCY.mismatch",
                        "The profile has {recorded} frequency, the rule requires {expected}. {reason}. " +
                            "Check it in ONYA and record it in the profile from {date}",
                    ).text(listOf("recorded" to recorded.adjective()) + params),
                    decision.citation,
                )
            }
        }
    }

    private fun hipaBand(
        profile: TaxpayerProfile,
        year: Int,
        input: YearChangeInput,
    ): YearChangeCheck {
        val code = "HIPA_BAND"
        val previous = year - 1
        if (!profile.isActiveOn(lastDayOfYear(previous)) && profile.businessStart.year >= year) {
            return YearChangeCheck(
                code,
                CheckStatus.OK,
                Template("yearChange.HIPA_BAND.firstYear", "First year: the banded method is chosen in the first annual return").text(),
                "Htv. 39/A. § (4) a)",
            )
        }
        if (!ruleBook.has(previous)) {
            return YearChangeCheck(
                code,
                CheckStatus.BLOCKED,
                Template("yearChange.HIPA_BAND.noRules", "No rule book for {year} with the local business tax (HIPA) bands")
                    .text("year" to previous),
                null,
            )
        }
        val revenue =
            input.previousYearRevenue
                ?: return YearChangeCheck(
                    code,
                    CheckStatus.ACTION,
                    Template(
                        "yearChange.HIPA_BAND.revenueMissing",
                        "Enter the revenue of {year}: it decides whether the banded local business tax (HIPA) can stay",
                    ).text("year" to previous),
                    "Htv. 39/A. § (2), (5)",
                )
        val result =
            hipaEngine.compute(
                profile,
                HipaInput(previous, revenue, HipaMethod.BANDED, advancePaid = Forint.ZERO, refundRequested = false),
            )
        return hipaBandOutcome(year, result)
    }

    /** Whether the banded HIPA of the year before [year] lets the banded method stay (Htv. 39/A. § (5)). */
    private fun hipaBandOutcome(
        year: Int,
        result: HipaResult,
    ): YearChangeCheck {
        val code = "HIPA_BAND"
        val previous = year - 1
        val band = result.band
        return when {
            result.generalMethodForcedNextYear -> {
                YearChangeCheck(
                    code,
                    CheckStatus.BLOCKED,
                    Template(
                        "yearChange.HIPA_BAND.generalForced",
                        "The annualised revenue of {previous} ({annualised#huf}) is above the banded limit: " +
                            "the general method is mandatory for {previous} and {year}, " +
                            "which this app does not compute",
                    ).text("previous" to previous, "annualised" to result.annualisedRevenue, "year" to year),
                    "Htv. 39/A. § (5)",
                )
            }

            band == null || result.isBlocked -> {
                YearChangeCheck(
                    code,
                    CheckStatus.BLOCKED,
                    Template("yearChange.HIPA_BAND.notComputable", "The local business tax (HIPA) of {year} cannot be computed: {issues}")
                        .text("year" to previous, "issues" to TextList(result.issues.map { it.asText() })),
                    "Htv. 39/A. §",
                )
            }

            else -> {
                YearChangeCheck(
                    code,
                    CheckStatus.OK,
                    Template(
                        "yearChange.HIPA_BAND.ok",
                        "The banded local business tax (HIPA) can stay; {previous} tax base band {base#huf} " +
                            "(annualised revenue {annualised#huf}), tax {tax#huf}, which is the {year} advance",
                    ).text(
                        "previous" to previous,
                        "base" to band.base,
                        "annualised" to result.annualisedRevenue,
                        "tax" to result.tax,
                        "year" to year,
                    ),
                    "Htv. 39/A. § (1)–(3), (9)",
                )
            }
        }
    }

    /**
     * Áfa tv. 192. § (2): choosing or leaving alanyi adómentesség for [year] is declared by the last
     * day of the year before. Eligibility needs the previous year's domestic supplies within the limit
     * (188. § (1) a)) and no forced exit in the two years before (191. § (3)).
     */
    private fun vatExemption(
        profile: TaxpayerProfile,
        year: Int,
        today: LocalDate,
        rules: TaxYearRules?,
        input: YearChangeInput,
    ): YearChangeCheck {
        val code = "VAT_EXEMPTION_DECISION"
        if (rules == null) {
            return YearChangeCheck(
                code,
                CheckStatus.BLOCKED,
                Template("yearChange.VAT_EXEMPTION_DECISION.noRules", "No rule book for {year} with the small business VAT exemption limit")
                    .text("year" to year),
                null,
            )
        }
        val limit = rules.vatSmallBusinessExemptionThreshold.value
        val supplies = input.previousYearDomesticSupplies
        val lockedUntil = input.lastForcedAamExitYear?.let { it + 2 }?.takeIf { year <= it }
        val status = profile.vatStatusOn(LocalDate.of(year, 1, 1))
        val exemptProblem = if (status == VatStatus.SMALL_BUSINESS_EXEMPT) exemptionProblem(year, lockedUntil, supplies, limit) else null
        val message = exemptProblem ?: exemptionDecision(year, today, status, eligible = eligibility(lockedUntil, supplies, limit), limit)
        return YearChangeCheck(code, message.first, message.second, "Áfa tv. 188. § (1)–(2), 191. § (3), 192. § (2)")
    }

    private fun eligibility(
        lockedUntil: Int?,
        supplies: Money?,
        limit: Money,
    ): Boolean? =
        when {
            lockedUntil != null -> false
            supplies == null -> null
            else -> supplies <= limit
        }

    /** Why a profile that is alanyi adómentes for [year] cannot stay so, or what is missing to tell; null if it can. */
    private fun exemptionProblem(
        year: Int,
        lockedUntil: Int?,
        supplies: Money?,
        limit: Money,
    ): Pair<CheckStatus, Text>? =
        when {
            lockedUntil != null -> {
                CheckStatus.BLOCKED to
                    Template(
                        "yearChange.VAT_EXEMPTION_DECISION.lockedOut",
                        "The profile has the small business VAT exemption for {year}, " +
                            "but it cannot be because of the exclusion lasting until the end of {lockedUntil}",
                    ).text("year" to year, "lockedUntil" to lockedUntil)
            }

            supplies == null -> {
                CheckStatus.ACTION to
                    Template(
                        "yearChange.VAT_EXEMPTION_DECISION.suppliesMissing",
                        "Enter the domestic supplies of {previous}: " +
                            "they decide whether the small business VAT exemption can stay ({limit#huf} limit)",
                    ).text("previous" to year - 1, "limit" to limit)
            }

            supplies > limit -> {
                CheckStatus.BLOCKED to
                    Template(
                        "yearChange.VAT_EXEMPTION_DECISION.overLimit",
                        "The profile has the small business VAT exemption for {year}, " +
                            "but it cannot be because the previous year's revenue of {supplies#huf} is above the {limit#huf} limit",
                    ).text("year" to year, "supplies" to supplies, "limit" to limit)
            }

            else -> {
                null
            }
        }

    private fun exemptionDecision(
        year: Int,
        today: LocalDate,
        status: VatStatus?,
        eligible: Boolean?,
        limit: Money,
    ): Pair<CheckStatus, Text> {
        val deadline = lastDayOfYear(year - 1)
        return when {
            today.isAfter(deadline) -> {
                CheckStatus.OK to declaredExemption(year, deadline, status)
            }

            eligible == false -> {
                CheckStatus.OK to
                    Template(
                        "yearChange.VAT_EXEMPTION_DECISION.notEligible",
                        "The small business VAT exemption cannot be chosen for {year}",
                    ).text("year" to year)
            }

            else -> {
                CheckStatus.ACTION to
                    Template(
                        "yearChange.VAT_EXEMPTION_DECISION.decide",
                        "Decide by {deadline} whether you will use the small business VAT exemption in {year} (limit: {limit#huf}); " +
                            "if it changes, notify NAV",
                    ).text("deadline" to deadline, "year" to year, "limit" to limit)
            }
        }
    }

    private fun declaredExemption(
        year: Int,
        deadline: LocalDate,
        status: VatStatus?,
    ): Text =
        if (status == null) {
            Template(
                "yearChange.VAT_EXEMPTION_DECISION.decidedNoStatus",
                "The small business VAT exemption for {year} had to be declared by {deadline}; " +
                    "the profile has no VAT status for {year}",
            ).text("year" to year, "deadline" to deadline)
        } else {
            Template(
                "yearChange.VAT_EXEMPTION_DECISION.decided",
                "The small business VAT exemption for {year} had to be declared by {deadline}; " +
                    "per the profile the business is {status} in {year}",
            ).text("year" to year, "deadline" to deadline, "status" to status.text())
        }

    private fun electronicFiling(
        profile: TaxpayerProfile,
        year: Int,
    ): YearChangeCheck {
        val standard = profile.vatStatusOn(LocalDate.of(year, 1, 1)) == VatStatus.STANDARD
        val mandatory = year >= EAFA_MANDATORY.value
        val template =
            when {
                mandatory && standard -> {
                    Template(
                        "yearChange.EAFA_CHANNEL.mandatory",
                        "In {year} the VAT return must be filed in the eÁFA system. " +
                            "ÁNYK is phased out form by form; ONYA is the recommended interface.",
                    )
                }

                mandatory -> {
                    Template(
                        "yearChange.EAFA_CHANNEL.mandatoryExempt",
                        "In {year} the VAT return must be filed in the eÁFA system " +
                            "(under the small business VAT exemption this affects only the rare returns). " +
                            "ÁNYK is phased out form by form; ONYA is the recommended interface.",
                    )
                }

                standard -> {
                    Template(
                        "yearChange.EAFA_CHANNEL.upcoming",
                        "From 1 January {mandatoryYear} the VAT return must be filed in the eÁFA system. " +
                            "ÁNYK is phased out form by form; ONYA is the recommended interface.",
                    )
                }

                else -> {
                    Template(
                        "yearChange.EAFA_CHANNEL.upcomingExempt",
                        "From 1 January {mandatoryYear} the VAT return must be filed in the eÁFA system " +
                            "(under the small business VAT exemption this affects only the rare returns). " +
                            "ÁNYK is phased out form by form; ONYA is the recommended interface.",
                    )
                }
            }
        val message = if (mandatory) template.text("year" to year) else template.text("mandatoryYear" to EAFA_MANDATORY.value)
        return YearChangeCheck("EAFA_CHANNEL", CheckStatus.OK, message, "${EAFA_MANDATORY.source}; $ANYK_SOURCE")
    }

    companion object {
        /** Not read in the law text itself: secondary sources only, so provisional. */
        val EAFA_MANDATORY: Sourced<Int> =
            Sourced.provisional(
                2028,
                "2026. évi LXXX. tv. szerint 2028. január 1-jétől szinte minden áfabevallónak kötelező " +
                    "(BDO, 2026-12-02; a törvényszöveget nem olvastuk)",
            )
        private const val ANYK_SOURCE = "ÁNYK fokozatos kivezetése nyomtatványonként (NAV 2026-10-15 javaslat, BDO 2026-12-02)"
    }
}

/** The VAT status as a word to nest in messages ("the business is {status}"). */
internal fun VatStatus.text(): Text =
    when (this) {
        VatStatus.STANDARD -> Template("vatStatus.STANDARD", "subject to VAT").text()
        VatStatus.SMALL_BUSINESS_EXEMPT -> Template("vatStatus.SMALL_BUSINESS_EXEMPT", "small business VAT exemption").text()
    }
