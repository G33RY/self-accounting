package hu.gergoimre.selfaccounting.core.calendar

import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.profile.IncomeTaxRegime
import hu.gergoimre.selfaccounting.core.profile.InsuranceStatus
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.FormCodes
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.TaxYearRules
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.time.lastDayOfYear
import java.time.LocalDate
import java.time.YearMonth

/**
 * Lists the filing, payment and owner obligations of a sole trader whose deadline falls in a date
 * range. Every fact comes from the effective-dated profile, day by day, so a mid-year change (entering
 * AAM, a new VAT frequency, a move) changes the obligations from the day it takes effect.
 *
 * Assumptions, each visible in the result:
 * - the local business tax uses the banded method (Htv. 39/A. §), the only one the app computes;
 * - the obligations are those of an átalányadózó sole trader; another regime is a blocking issue;
 * - a business that ends in the window needs closing returns (záró bevallás) with other deadlines,
 *   which are not listed and raise an issue.
 */
class ObligationCalendar(private val ruleBook: RuleBook) {
    private val workingDays = ruleBook.workingDays

    fun between(profile: TaxpayerProfile, from: LocalDate, to: LocalDate): ObligationCalendarResult {
        require(!to.isBefore(from)) { "Range end $to is before start $from" }
        val issues = mutableListOf<Issue>()
        issues += profile.overlapIssues()

        // A deadline in [from, to] can belong to a period of the previous year (Q4, annual returns).
        val firstYear = maxOf(from.year - 1, profile.businessStart.year)
        val lastYear = minOf(to.year, profile.businessEnd?.year ?: to.year)
        val candidates = (firstYear..lastYear).flatMap { year -> candidatesOf(profile, year, issues) }

        val inRange = candidates.filter { !it.obligation.deadline.isBefore(from) && !it.obligation.deadline.isAfter(to) }
        inRange.mapNotNull { it.fallbackFor }.distinct().forEach { year ->
            issues += Template(
                "issue.RULES_MISSING.estimated",
                "No rule book for {year}: the deadlines of the {year} periods were estimated from the latest rule book, " +
                    "the form code is unknown",
            ).issue(blocking = false, "year" to year)
        }
        checkProfileCoverage(profile, LocalDate.of(firstYear, 1, 1), to, issues)
        profile.businessEnd?.let { end ->
            if (!end.isBefore(LocalDate.of(firstYear, 1, 1)) && !end.isAfter(to)) {
                issues += Template(
                    "issue.BUSINESS_END_NOT_COVERED",
                    "The business ends on {date}: the calendar does not include the deadlines of the closing returns; " +
                        "agree them with an accountant",
                ).issue(blocking = false, "date" to end)
            }
        }

        val obligations = inRange.map { it.obligation }.sortedWith(compareBy({ it.deadline }, { it.kind.ordinal }, { it.period.start }))
        return ObligationCalendarResult(obligations, issues.distinct())
    }

    private fun candidatesOf(profile: TaxpayerProfile, year: Int, issues: MutableList<Issue>): List<Candidate> {
        val rules = rulesFor(year)
        if (rules == null) {
            issues += Template(
                "issue.RULES_MISSING.none",
                "No rule book for {year} or earlier: the obligations of {year} cannot be listed",
            ).issue(blocking = true, "year" to year)
            return emptyList()
        }
        val context = YearContext(profile, year, rules)
        if (context.activeDays.isEmpty()) return emptyList()
        return vatReturns(context, issues) +
            contributionReturns(context) +
            annualIncomeTax(context) +
            localBusinessTax(context) +
            chamberFee(context) +
            vatExemptionDecision(context) +
            ownerTasks(context)
    }

    // ---- VAT and A60 ----------------------------------------------------------------------------

    /**
     * VAT periods from runs of days with the same filing cadence. An AAM taxpayer always files monthly
     * when it has to file at all (Art. 2. melléklet I. B) 3.4). A switch from annual filing ends the
     * annual period at a quarter end, filed by the quarterly deadline (3.1.4, 3.1.6).
     */
    private fun vatReturns(year: YearContext, issues: MutableList<Issue>): List<Candidate> {
        val profile = year.profile
        val runs = year.activeDays.runsBy { cadenceOn(profile, it) }.mapNotNull { run -> run.value?.let { Run(run.start, run.end, it) } }
        val misalignedChanges = sortedSetOf<LocalDate>()
        val obligations = runs.flatMap { run ->
            val cadence = run.value
            val periods = when (cadence) {
                VatFilingFrequency.MONTHLY -> monthsOf(run.start, run.end).map { clip(it.atDay(1), it.atEndOfMonth(), run.range) }
                VatFilingFrequency.QUARTERLY -> quartersOf(run.start, run.end).map { clip(it.firstDay, it.lastDay, run.range) }
                VatFilingFrequency.ANNUAL -> listOf(run.range)
            }
            misalignedChanges += misalignedChanges(profile, cadence, run)
            if (cadence == VatFilingFrequency.ANNUAL && run.days().any(profile::hasEuVatNumberOn)) {
                issues += Template(
                    "issue.VAT_ANNUAL_WITH_EU_NUMBER",
                    "With an EU VAT number the VAT return cannot be annual (Tax Procedure Act, Annex 2, I. B) 3.1.3–3.1.4): " +
                        "correct the frequency for {from}..{to}",
                ).issue(blocking = true, "from" to run.start, "to" to run.end)
            }
            periods.flatMap { period -> vatPeriodObligations(year, cadence, period) }
        }
        misalignedChanges.forEach { day ->
            issues += Template(
                "issue.VAT_FREQUENCY_CHANGE_MID_PERIOD",
                "The VAT filing frequency changes on {date}, which is not the boundary of a filing period: " +
                    "check the transitional return (Tax Procedure Act, Annex 2, I. B) 3.1.12)",
            ).issue(blocking = false, "date" to day)
        }
        return obligations
    }

    private fun vatPeriodObligations(year: YearContext, cadence: VatFilingFrequency, period: DateRange): List<Candidate> {
        val end = period.closedEnd()
        val deadlines = year.rules.deadlines.value
        val nominal = if (cadence == VatFilingFrequency.ANNUAL && end == lastDayOfYear(end.year)) {
            deadlines.annualVat.atYear(end.year + 1)
        } else {
            YearMonth.from(end).plusMonths(1).atDay(deadlines.periodicVatDayOfMonth)
        }
        val days = period.days()
        val requirement = if (days.any { year.profile.vatStatusOn(it) == VatStatus.STANDARD }) Requirement.UNCONDITIONAL
        else Requirement.onlyIf(ObligationCondition.SELF_ASSESSED_OR_EU_TRADE)
        val accounts = year.rules.navAccounts.value
        val vat = year.legal(
            kind = ObligationKind.VAT_RETURN,
            period = period,
            formCode = year.form { it.vatReturn },
            nominal = nominal,
            requirement = requirement,
            payments = listOf(
                PaymentInfo(TaxType.VAT, accounts.vat, Template("obligation.payment.vat", "NAV VAT collection account").text()),
            ),
            legalBasis = "Art. 2. melléklet I. B) 1.1, 2.1, 3.1, 3.4; Art. 3. melléklet I. 2.1",
        )
        val hasEuNumber = cadence != VatFilingFrequency.ANNUAL && days.any(year.profile::hasEuVatNumberOn)
        val a60 = if (!hasEuNumber) null else year.legal(
            kind = ObligationKind.EU_RECAPITULATIVE_STATEMENT,
            period = period,
            formCode = year.form { it.recapitulativeStatement },
            nominal = nominal,
            requirement = Requirement.onlyIf(ObligationCondition.EU_TRADE_IN_PERIOD),
            payments = emptyList(),
            legalBasis = "Áfa tv. 4/A. sz. melléklet I. 2. és 8.",
        )
        return listOfNotNull(vat, a60)
    }

    private fun cadenceOn(profile: TaxpayerProfile, day: LocalDate): VatFilingFrequency? = when (profile.vatStatusOn(day)) {
        VatStatus.SMALL_BUSINESS_EXEMPT -> VatFilingFrequency.MONTHLY
        VatStatus.STANDARD -> profile.vatFrequencyOn(day)
        null -> null
    }

    /**
     * Days on which the cadence changes inside a filing period of the old or the new cadence; the
     * law's transition rules for that (Art. 2. melléklet 3.1.12, 3.1.14) are not modelled.
     */
    private fun misalignedChanges(profile: TaxpayerProfile, cadence: VatFilingFrequency, run: Run<*>): List<LocalDate> {
        val startsOk = run.start == profile.businessStart || when (cadence) {
            VatFilingFrequency.MONTHLY -> run.start.dayOfMonth == 1
            VatFilingFrequency.QUARTERLY -> run.start == Quarter.of(run.start).firstDay
            VatFilingFrequency.ANNUAL -> run.start.dayOfYear == 1
        }
        val endsOk = run.end == profile.businessEnd || when (cadence) {
            VatFilingFrequency.MONTHLY -> run.end == YearMonth.from(run.end).atEndOfMonth()
            VatFilingFrequency.QUARTERLY, VatFilingFrequency.ANNUAL -> run.end == Quarter.of(run.end).lastDay
        }
        return listOfNotNull(if (startsOk) null else run.start, if (endsOk) null else run.end.plusDays(1))
    }

    // ---- 2658, SZJA, HIPA, chamber, AAM decision -----------------------------------------------

    private fun contributionReturns(year: YearContext): List<Candidate> {
        val accounts = year.rules.navAccounts.value
        return quartersOf(year.activeDays.first(), year.activeDays.last()).map { quarter ->
            val period = clip(quarter.firstDay, quarter.lastDay, year.activeRange)
            val suspended = period.days().all { year.profile.insuranceOn(it) == InsuranceStatus.SUSPENDED }
            year.legal(
                kind = ObligationKind.CONTRIBUTIONS_RETURN,
                period = period,
                formCode = year.form { it.contributionsReturn },
                nominal = YearMonth.from(quarter.lastDay).plusMonths(1).atDay(year.rules.deadlines.value.contributionsDayOfMonth),
                requirement = Requirement.UNCONDITIONAL,
                payments = listOf(
                    PaymentInfo(
                        TaxType.PERSONAL_INCOME_TAX,
                        accounts.personalIncomeTax,
                        Template("obligation.payment.atalanyAdvance", "Flat-rate tax advance").text(),
                    ),
                    PaymentInfo(
                        TaxType.SOCIAL_SECURITY_CONTRIBUTION,
                        accounts.socialSecurityContribution,
                        Template("obligation.payment.tb", "Social security contribution (TB)").text(),
                    ),
                    PaymentInfo(
                        TaxType.SOCIAL_CONTRIBUTION_TAX,
                        accounts.socialContributionTax,
                        Template("obligation.payment.szocho", "Social contribution tax (szocho)").text(),
                    ),
                ),
                legalBasis = "Art. 50. § (1a); Art. 3. melléklet I. 1.1.3 és 4.1.3",
            ).withReasons(
                if (suspended) {
                    listOf(
                        Template(
                            "obligation.provisional.suspendedQuarter",
                            "Suspended for the whole quarter: secondary sources say no 2658 is needed then; " +
                                "this was not verified from the law",
                        ).text(),
                    )
                } else {
                    emptyList()
                },
            )
        }
    }

    private fun annualIncomeTax(year: YearContext): Candidate = year.legal(
        kind = ObligationKind.ANNUAL_INCOME_TAX_RETURN,
        period = year.activeRange,
        formCode = year.form { it.annualIncomeTax },
        nominal = year.rules.deadlines.value.annualIncomeTax.atYear(year.year + 1),
        requirement = Requirement.UNCONDITIONAL,
        payments = listOf(
            PaymentInfo(
                TaxType.PERSONAL_INCOME_TAX,
                year.rules.navAccounts.value.personalIncomeTax,
                Template("obligation.payment.szjaBalance", "Personal income tax (SZJA) balance").text(),
            ),
        ),
        legalBasis = "Art. 2. melléklet I. B) 2.2; Art. 3. melléklet I. 1.2.4",
    )

    /**
     * Banded HIPA (Htv. 39/A. §): the return for the year is due May 31 of the next year (7), but is
     * needed only if the tax exceeds the advance or a refund is asked (8), except in the first year,
     * where it carries the method choice (4) a). From the second year an advance equal to the previous
     * year's tax is due May 31 of the year itself (9).
     */
    private fun localBusinessTax(year: YearContext): List<Candidate> {
        val day = year.rules.deadlines.value.localBusinessTax
        val firstYear = year.profile.businessStart.year == year.year
        val municipalities = year.activeDays.mapNotNull(year.profile::municipalityOn).distinct()
        val payments = municipalities.ifEmpty { listOf(null) }.map { m ->
            PaymentInfo(
                TaxType.LOCAL_BUSINESS_TAX,
                account = null,
                note = if (m == null) {
                    Template(
                        "obligation.payment.hipa.seat",
                        "Local business tax collection account of the municipality of the registered seat (not in the rule book)",
                    ).text()
                } else {
                    Template(
                        "obligation.payment.hipa",
                        "Local business tax collection account of the {municipality} municipality (not in the rule book)",
                    ).text("municipality" to m.name)
                },
            )
        }
        val annualReturn = year.legal(
            kind = ObligationKind.LOCAL_BUSINESS_TAX_RETURN,
            period = year.activeRange,
            formCode = year.form { it.localBusinessTax },
            nominal = day.atYear(year.year + 1),
            requirement = if (firstYear) {
                Requirement.UNCONDITIONAL
            } else {
                Requirement.onlyIf(ObligationCondition.HIPA_TAX_EXCEEDS_ADVANCE_OR_REFUND)
            },
            payments = payments,
            legalBasis = "Htv. 39/A. § (4) a), (7), (8); Art. 2. melléklet II. A) 1. a)",
        )
        val advance = if (firstYear) null else year.legal(
            kind = ObligationKind.LOCAL_BUSINESS_TAX_ADVANCE,
            period = year.activeRange,
            formCode = null,
            nominal = day.atYear(year.year),
            requirement = Requirement.UNCONDITIONAL,
            payments = payments,
            legalBasis = "Htv. 39/A. § (9): az előleg az előző évi adó",
        )
        return listOfNotNull(annualReturn, advance)
    }

    private fun chamberFee(year: YearContext): List<Candidate> {
        if (year.fallbackFor != null) return emptyList()
        val fee = year.rules.chamberFee
        val value = fee.value ?: return emptyList()
        val start = year.profile.businessStart
        val startUpDue = if (start.year == year.year) nthWorkingDayAfter(start, value.startUpDueWorkingDays) else null
        val nominal = if (startUpDue != null && startUpDue.isAfter(value.dueDate)) startUpDue else value.dueDate
        val reasons = buildList {
            if (fee.isProvisional) {
                add(
                    Template(
                        "obligation.provisional.chamberFeeSource",
                        "The chamber fee data comes from a secondary source, not from the law",
                    ).text(),
                )
            }
            if (nominal == startUpDue) {
                add(
                    Template(
                        "obligation.provisional.chamberRegistration",
                        "The chamber registration day was taken to be the start of the activity",
                    ).text(),
                )
            }
        }
        return listOf(
            year.legal(
                kind = ObligationKind.CHAMBER_FEE,
                period = year.activeRange,
                formCode = null,
                nominal = nominal,
                requirement = Requirement.UNCONDITIONAL,
                payments = listOf(
                    PaymentInfo(
                        TaxType.CHAMBER_FEE,
                        null,
                        Template(
                            "obligation.payment.chamberFee",
                            "{amount#huf} to the MKIK central account, with the tax number in the payment reference",
                        ).text("amount" to value.amount),
                    ),
                ),
                legalBasis = fee.source,
            ).withReasons(reasons),
        )
    }

    /**
     * Choosing or leaving alanyi adómentesség for the next year is notified by the last day of the year
     * (Áfa tv. 192. § (2)). The date is kept as is: moving a year-end deadline into January is not
     * something to rely on.
     */
    private fun vatExemptionDecision(year: YearContext): List<Candidate> {
        val yearEnd = lastDayOfYear(year.year)
        if (!year.profile.isActiveOn(yearEnd)) return emptyList()
        val obligation = Obligation(
            kind = ObligationKind.VAT_EXEMPTION_DECISION,
            period = DateRange(LocalDate.of(year.year + 1, 1, 1), lastDayOfYear(year.year + 1)),
            formCode = null,
            nominalDueDate = yearEnd,
            deadline = yearEnd,
            requirement = Requirement.onlyIf(ObligationCondition.VAT_EXEMPTION_CHANGE_WANTED),
            payments = emptyList(),
            legalBasis = "Áfa tv. 192. § (2)",
            provisionalReasons = emptyList(),
            ownerTask = false,
        )
        return listOf(Candidate(obligation, null))
    }

    // ---- Owner tasks ----------------------------------------------------------------------------

    /** Routines from docs/app-terv.md "Ütemezett feladatok"; their dates are the app's, not the law's. */
    private fun ownerTasks(year: YearContext): List<Candidate> {
        val first = year.activeDays.first()
        val last = year.activeDays.last()
        val statements = monthsOf(first, last).map { month ->
            ownerTask(
                ObligationKind.BANK_STATEMENT_UPLOAD,
                clip(month.atDay(1), month.atEndOfMonth(), year.activeRange),
                month.plusMonths(1).atDay(OWNER_TASK_DAY),
            )
        }
        val quietAccount = quartersOf(first, last).map { quarter ->
            ownerTask(
                ObligationKind.QUIET_ACCOUNT_CHECK,
                clip(quarter.firstDay, quarter.lastDay, year.activeRange),
                YearMonth.from(quarter.lastDay).plusMonths(1).atDay(OWNER_TASK_DAY),
            )
        }
        val activeLastYear = year.profile.isActiveOn(lastDayOfYear(year.year - 1))
        val checklist = if (activeLastYear && year.profile.isActiveOn(LocalDate.of(year.year, 1, 1))) {
            val january = YearMonth.of(year.year, 1)
            listOf(
                ownerTask(
                    ObligationKind.YEAR_CHANGE_CHECKLIST,
                    DateRange(january.atDay(1), january.atEndOfMonth()),
                    january.atEndOfMonth(),
                ),
            )
        } else {
            emptyList()
        }
        return statements + quietAccount + checklist
    }

    private fun ownerTask(kind: ObligationKind, period: DateRange, due: LocalDate) = Candidate(
        Obligation(
            kind = kind,
            period = period,
            formCode = null,
            nominalDueDate = due,
            deadline = due,
            requirement = Requirement.UNCONDITIONAL,
            payments = emptyList(),
            legalBasis = "docs/app-terv.md, Ütemezett feladatok",
            provisionalReasons = emptyList(),
            ownerTask = true,
        ),
        null,
    )

    // ---- Profile coverage -----------------------------------------------------------------------

    private fun checkProfileCoverage(profile: TaxpayerProfile, from: LocalDate, to: LocalDate, issues: MutableList<Issue>) {
        val days = daysBetween(from, to).filter(profile::isActiveOn)
        fun report(template: Template, missing: (LocalDate) -> Boolean) {
            days.filter(missing).runsBy { true }.forEach { run ->
                issues += template.issue(blocking = true, "from" to run.start, "to" to run.end)
            }
        }
        report(Template("issue.VAT_STATUS_MISSING.profile", "Missing from the profile: VAT status, {from}..{to}")) {
            profile.vatStatusOn(it) == null
        }
        report(Template("issue.VAT_FREQUENCY_MISSING.profile", "Missing from the profile: VAT filing frequency, {from}..{to}")) {
            profile.vatStatusOn(it) == VatStatus.STANDARD && profile.vatFrequencyOn(it) == null
        }
        report(
            Template(
                "issue.INSURANCE_MISSING.profile",
                "Missing from the profile: insurance status (main or second job), {from}..{to}",
            ),
        ) { profile.insuranceOn(it) == null }
        report(
            Template(
                "issue.MUNICIPALITY_MISSING.profile",
                "Missing from the profile: local business tax (HIPA) municipality, {from}..{to}",
            ),
        ) { profile.municipalityOn(it) == null }
        report(Template("issue.REGIME_MISSING.profile", "Missing from the profile: personal income tax (SZJA) regime, {from}..{to}")) {
            profile.regimeOn(it) == null
        }
        val otherRegimes = days.mapNotNull(profile::regimeOn).filter { it != IncomeTaxRegime.ATALANY }.distinct()
        if (otherRegimes.isNotEmpty()) {
            issues += Template(
                "issue.REGIME_UNSUPPORTED.calendar",
                "The calendar only knows the obligations of a flat-rate taxpayer (átalányadózó); the profile has: {regimes}",
            ).issue(blocking = true, "regimes" to otherRegimes)
        }
    }

    // ---- Helpers --------------------------------------------------------------------------------

    /** The rule book for [year], or the latest earlier one as a provisional stand-in; null if none is older. */
    private fun rulesFor(year: Int): Pair<TaxYearRules, Boolean>? {
        if (ruleBook.has(year)) return ruleBook.forYear(year) to true
        val earlier = (year - 1 downTo year - MAX_FALLBACK_YEARS).firstOrNull(ruleBook::has) ?: return null
        return ruleBook.forYear(earlier) to false
    }

    private inner class YearContext(val profile: TaxpayerProfile, val year: Int, resolved: Pair<TaxYearRules, Boolean>) {
        val rules: TaxYearRules = resolved.first
        val fallbackFor: Int? = if (resolved.second) null else year
        val activeDays: List<LocalDate> = daysBetween(LocalDate.of(year, 1, 1), lastDayOfYear(year)).filter(profile::isActiveOn)
        val activeRange: DateRange get() = DateRange(activeDays.first(), activeDays.last())

        fun form(pick: (FormCodes) -> String): String? =
            if (fallbackFor == null) pick(rules.forms.value) else null

        fun legal(
            kind: ObligationKind,
            period: DateRange,
            formCode: String?,
            nominal: LocalDate,
            requirement: Requirement,
            payments: List<PaymentInfo>,
            legalBasis: String,
        ): Candidate {
            val deadline = workingDays.deadline(nominal)
            val reasons = buildList {
                if (fallbackFor != null) {
                    add(
                        Template(
                            "obligation.provisional.fallbackRules",
                            "No rule book for {year}: the deadline rules of {rulesYear} were used",
                        ).text("year" to fallbackFor, "rulesYear" to rules.year),
                    )
                }
                if (formCode != null && rules.forms.isProvisional) {
                    add(
                        Template("obligation.provisional.formCode", "The form codes for {year} are not confirmed yet")
                            .text("year" to rules.year),
                    )
                }
                if (rules.deadlines.isProvisional) {
                    add(
                        Template("obligation.provisional.deadlineRule", "The deadline rules for {year} are not confirmed yet")
                            .text("year" to rules.year),
                    )
                }
                if (workingDays.isProvisional(nominal)) {
                    listOf(nominal.year, deadline.year).distinct().map(workingDays::calendarFor)
                        .filter { it.extraRestDays.isProvisional || it.workingSaturdays.isProvisional || it.fixedHolidays.isProvisional }
                        .forEach {
                            add(
                                Template(
                                    "obligation.provisional.workingDays",
                                    "The working-day calendar of {year} is not final: a decree may still move working days",
                                ).text("year" to it.year),
                            )
                        }
                }
            }
            val obligation = Obligation(
                kind,
                period,
                formCode,
                nominal,
                deadline,
                requirement,
                payments,
                legalBasis,
                reasons,
                ownerTask = false,
            )
            return Candidate(obligation, fallbackFor)
        }
    }

    private fun nthWorkingDayAfter(start: LocalDate, n: Int): LocalDate {
        var day = start
        var counted = 0
        while (counted < n) {
            day = day.plusDays(1)
            if (workingDays.isWorkingDay(day)) counted++
        }
        return day
    }

    private class Candidate(val obligation: Obligation, val fallbackFor: Int?) {
        /** This candidate with [extra] provisional reasons after its own. */
        fun withReasons(extra: List<Text>): Candidate =
            Candidate(obligation.copy(provisionalReasons = obligation.provisionalReasons + extra), fallbackFor)
    }

    companion object {
        /** Owner tasks fall on the 3rd: "hónap 1–3." and "negyedév első napjai" in docs/app-terv.md. */
        private const val OWNER_TASK_DAY = 3
        private const val MAX_FALLBACK_YEARS = 5
    }
}

/** The filing frequency as an adjective, to nest in messages ("a monthly VAT filer"). */
internal fun VatFilingFrequency.adjective(): Text = when (this) {
    VatFilingFrequency.MONTHLY -> Template("vatFrequency.MONTHLY", "monthly").text()
    VatFilingFrequency.QUARTERLY -> Template("vatFrequency.QUARTERLY", "quarterly").text()
    VatFilingFrequency.ANNUAL -> Template("vatFrequency.ANNUAL", "annual").text()
}

/** A maximal stretch of consecutive days sharing [value]. */
internal data class Run<out T>(val start: LocalDate, val end: LocalDate, val value: T) {
    val range: DateRange get() = DateRange(start, end)

    fun days(): List<LocalDate> = daysBetween(start, end)
}

/** Groups consecutive days (a gap of more than one day also starts a new run) by [key]. */
internal fun <T> List<LocalDate>.runsBy(key: (LocalDate) -> T): List<Run<T>> {
    val runs = mutableListOf<Run<T>>()
    for (day in this) {
        val k = key(day)
        val last = runs.lastOrNull()
        if (last != null && last.value == k && last.end.plusDays(1) == day) runs[runs.size - 1] = last.copy(end = day)
        else runs += Run(day, day, k)
    }
    return runs
}

internal fun daysBetween(from: LocalDate, to: LocalDate): List<LocalDate> =
    generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()

/** The end of a range this calendar built itself: its periods are always closed. */
private fun DateRange.closedEnd(): LocalDate = checkNotNull(end) { "Open-ended period $this" }

private fun DateRange.days(): List<LocalDate> = daysBetween(start, closedEnd())

private fun clip(start: LocalDate, end: LocalDate, within: DateRange): DateRange =
    DateRange(maxOf(start, within.start), minOf(end, within.closedEnd()))

private fun monthsOf(from: LocalDate, to: LocalDate): List<YearMonth> =
    generateSequence(YearMonth.from(from)) { it.plusMonths(1) }.takeWhile { !it.isAfter(YearMonth.from(to)) }.toList()

private fun quartersOf(from: LocalDate, to: LocalDate): List<Quarter> =
    generateSequence(Quarter.of(from)) { it.next() }.takeWhile { it <= Quarter.of(to) }.toList()
