package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.filing.api.ComputedFiling
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.HipaAdvances
import hu.gergoimre.selfaccounting.app.filing.api.HipaSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.Payment
import hu.gergoimre.selfaccounting.app.filing.api.QuarterSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.RevenueItemSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatLineSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.firstDayOf
import hu.gergoimre.selfaccounting.app.platform.common.lastDayOf
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.IssueAggregation
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.atalany.AtalanyYearResult
import hu.gergoimre.selfaccounting.core.atalany.QuarterResult
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.hipa.HipaEngine
import hu.gergoimre.selfaccounting.core.hipa.HipaInput
import hu.gergoimre.selfaccounting.core.hipa.HipaMethod
import hu.gergoimre.selfaccounting.core.hipa.HipaResult
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.rules.NavAccounts
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.TaxYearRules
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import hu.gergoimre.selfaccounting.core.vat.VatLineKind
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate
import java.time.Month
import java.time.YearMonth

/** A period the app builds a filing for, with any problem found while deciding the period itself. */
data class FilingPeriod(
    val kind: FilingKind,
    val start: LocalDate,
    val end: LocalDate,
    val issues: List<Issue> = emptyList(),
)

/** The annual SZJA figures of a year with its problems; [figures] is null when the rule book does not have the year. */
data class AnnualIncomeTax(
    val figures: Figures?,
    val issues: List<Issue>,
) {
    /** The year's átalány result and the form code of the annual return (e.g. 26SZJA). */
    data class Figures(
        val form: String,
        val year: AtalanyYearResult,
    )
}

/**
 * Builds one filing from stored data with the core engines. Pure with respect to the database
 * except for reading inputs; versioning and state live in [FilingService].
 */
@Component
class FilingCalculator(
    private val inputs: FilingInputs,
    private val vatEngine: VatEngine,
    private val atalanyEngine: AtalanyEngine,
    private val ruleBook: RuleBook,
    private val deadlines: FilingDeadlines,
    private val bank: BankTransactionService,
    private val hipaAdvances: HipaAdvances,
    private val props: AppProperties,
    private val json: Json,
    private val capitalAssets: CapitalAssetQuestions,
    private val assetIssues: AssetReturnIssues,
) {
    private val hipaEngine = HipaEngine(ruleBook)

    /** VAT periods that have ended before [today], from the business start (at most [HISTORY_YEARS] back). */
    fun vatPeriods(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): List<FilingPeriod> = VatPeriods.between(profile, YearMonth.from(windowStart(profile, today)), YearMonth.from(today).minusMonths(1))

    /** The VAT period [day] falls in, as [vatPeriods] forms it once it has ended; null when the business was not active then. */
    fun vatPeriodOf(
        profile: TaxpayerProfile,
        day: LocalDate,
    ): FilingPeriod? =
        VatPeriods
            .between(profile, YearMonth.of(day.year, Month.JANUARY), YearMonth.of(day.year, Month.DECEMBER))
            .firstOrNull { !day.isBefore(it.start) && !day.isAfter(it.end) }

    fun contributionQuarters(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): List<FilingPeriod> {
        var q = Quarter.of(windowStart(profile, today))
        val result = mutableListOf<FilingPeriod>()
        while (q.lastDay.isBefore(today)) {
            if (profile.isActiveOn(q.firstDay) || profile.isActiveOn(q.lastDay) || (profile.businessStart in q.firstDay..q.lastDay)) {
                result += FilingPeriod(FilingKind.CONTRIBUTIONS_2658, q.firstDay, q.lastDay)
            }
            q = q.next()
        }
        return result
    }

    /** Each finished calendar year the business was active in: the HIPA return is yearly (Htv. 39/A. §). */
    fun hipaYears(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): List<FilingPeriod> =
        (windowStart(profile, today).year until today.year).mapNotNull { year ->
            val start = maxOf(firstDayOf(year), profile.businessStart)
            val end = minOf(lastDayOf(year), profile.businessEnd ?: lastDayOf(year))
            if (end.isBefore(start)) null else FilingPeriod(FilingKind.HIPA, start, end)
        }

    private fun windowStart(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): LocalDate = maxOf(profile.businessStart, firstDayOf(today.year - HISTORY_YEARS))

    /** [carriedForward]: row 86 of the previous period in thousand forints, or an issue when it is unknown. */
    fun computeVat(
        profile: TaxpayerProfile,
        profileVersion: Int,
        period: FilingPeriod,
        carriedForward: Result<BigDecimal>,
    ): ComputedFiling {
        val issues = period.issues.toMutableList()
        val year = period.end.year
        val rules = if (ruleBook.has(year)) ruleBook.forYear(year) else null
        if (rules == null) issues += rulesMissingIssue(year)
        val carry =
            carriedForward.getOrElse {
                issues += (it as? CarryForwardUnknown)?.issue ?: throw it
                BigDecimal.ZERO
            }
        val vatInputs = inputs.vatLines(period.start, period.end)
        issues += vatInputs.issues
        val assets = capitalAssets.of(profile, period.start, period.end, vatInputs.lines)
        issues += assets.issues
        issues += assetIssues.of(vatInputs)
        val engine =
            vatEngine.computePeriod(
                profile,
                DateRange(period.start, period.end),
                vatInputs.lines,
                Money.ofUnits(carry, Forint.THOUSAND, Forint.HUF),
                capitalAssetAdjustment = assets.payable,
                capitalAssetExtraDeduction = assets.extraDeduction,
            )
        issues += engine.issues

        val deadline = deadline(profile, period)
        val provisional =
            vatProvisional(
                rules,
                deadline,
                reversesDeduction =
                    vatInputs.lines.any {
                        it.kind ==
                            VatLineKind.DEDUCTION_REVERSAL
                    },
            )
        val payableHuf = engine.payable.amount
        val result =
            mapOf(
                "form" to rules?.forms?.value?.vatReturn,
                "a60Form" to rules?.forms?.value?.recapitulativeStatement,
                "vat" to VatResultSnapshot.of(engine),
            )
        val hashInput =
            mapOf(
                "kind" to period.kind,
                "start" to period.start,
                "end" to period.end,
                "profileVersion" to profileVersion,
                "lines" to vatInputs.lines.map(VatLineSnapshot::of),
                "carry" to carry,
                "periodIssues" to period.issues,
                "provisional" to provisional,
            ) + (if (assets.hashInput.isEmpty()) emptyMap() else mapOf("capitalAssets" to assets.hashInput))
        return computed(
            period,
            issues,
            provisional,
            deadline?.first,
            Outcome(engine.returnRequired, result, hashInput, payableHuf, vatPayments(rules, payableHuf), vatInputs.invoiceIds),
        )
    }

    private fun vatProvisional(
        rules: TaxYearRules?,
        deadline: Pair<LocalDate, Boolean>?,
        reversesDeduction: Boolean,
    ): List<String> =
        buildList {
            rules?.let { r ->
                if (r.forms.isProvisional) add("forms (${r.forms.source})")
                if (r.navAccounts.isProvisional) add("navAccounts (${r.navAccounts.source})")
                val storno = r.purchaseStornoCorrection
                if (reversesDeduction && storno.isProvisional) add("purchaseStornoCorrection (${storno.source})")
            }
            if (deadline?.second == true) add(WORKING_DAYS_PROVISIONAL)
        }

    private fun vatPayments(
        rules: TaxYearRules?,
        payableHuf: BigDecimal,
    ): List<Payment> =
        if (rules != null && payableHuf.signum() > 0) {
            listOf(Payment(Catalog.text("payment.label.VAT"), rules.navAccounts.value.vat, payableHuf, reference(), TaxType.VAT))
        } else {
            emptyList()
        }

    /** The közlemény of a tax payment: the owner's adóazonosító jel, when it is set. */
    private fun reference(): String? = props.ownerTaxId.ifBlank { null }

    fun computeContributions(
        profile: TaxpayerProfile,
        profileVersion: Int,
        period: FilingPeriod,
    ): ComputedFiling {
        val quarter = Quarter.of(period.start)
        val issues = period.issues.toMutableList()
        val deadline = deadline(profile, period)
        if (!ruleBook.has(quarter.year)) return rulesMissing(period, quarter.year, profileVersion, issues, deadline)
        val rules = ruleBook.forYear(quarter.year)
        val revenue = inputs.revenue(profile, firstDayOf(quarter.year), quarter.lastDay)
        issues += revenue.issues
        val year = atalanyEngine.computeYear(profile, quarter.year, revenue.items)
        issues += year.issues
        val q = year.quarters.firstOrNull { it.quarter == quarter }
        val provisional = year.provisionalInputs + listOfNotNull(if (deadline?.second == true) WORKING_DAYS_PROVISIONAL else null)
        val payments = q?.let { contributionPayments(rules.navAccounts.value, it) }.orEmpty()
        val result =
            mapOf(
                "form" to rules.forms.value.contributionsReturn,
                "quarter" to q?.let(QuarterSnapshot::of),
                "year" to
                    mapOf(
                        "revenueCap" to year.revenueCap.amount,
                        "revenueTotal" to year.revenueTotal.amount,
                        "revenueLeftTaxFree" to year.revenueLeftTaxFree.amount,
                    ),
            )
        val hashInput =
            mapOf(
                "kind" to period.kind,
                "start" to period.start,
                "end" to period.end,
                "profileVersion" to profileVersion,
                "revenue" to revenue.items.map(RevenueItemSnapshot::of),
                "provisional" to provisional,
            )
        return computed(
            period,
            issues,
            provisional,
            deadline?.first,
            Outcome(q != null, result, hashInput, payments.sumOf { it.amountHuf }, payments, revenue.invoiceIds),
        )
    }

    /** The quarter's SZJA, TB and SZOCHO transfers that have something to pay. */
    private fun contributionPayments(
        accounts: NavAccounts,
        q: QuarterResult,
    ): List<Payment> =
        listOf(
            Payment(
                Catalog.text("payment.label.SZJA"),
                accounts.personalIncomeTax,
                q.personalIncomeTaxAdvance.amount,
                reference(),
                TaxType.SZJA,
            ),
            Payment(
                Catalog.text("payment.label.TB"),
                accounts.socialSecurityContribution,
                q.socialSecurity.amount,
                reference(),
                TaxType.TB,
            ),
            Payment(
                Catalog.text("payment.label.SZOCHO"),
                accounts.socialContributionTax,
                q.socialContributionTax.amount,
                reference(),
                TaxType.SZOCHO,
            ),
        ).filter { it.amountHuf.signum() > 0 }

    /** A required filing of a year the rule book does not have: blocked until the year's rules are added. */
    private fun rulesMissing(
        period: FilingPeriod,
        year: Int,
        profileVersion: Int,
        issues: MutableList<Issue>,
        deadline: Pair<LocalDate, Boolean>?,
    ): ComputedFiling {
        issues += rulesMissingIssue(year)
        val hashInput = mapOf("kind" to period.kind, "start" to period.start, "profileVersion" to profileVersion, "rulesMissing" to true)
        return computed(period, issues, emptyList(), deadline?.first, Outcome(true, emptyMap(), hashInput, null, emptyList()))
    }

    /** Every return of a year the rule book does not have is blocked by this one issue; nothing is guessed. */
    private fun rulesMissingIssue(year: Int): Issue = issue("RULES_MISSING", blocking = true, "year" to year)

    /**
     * The year's flat-rate (átalány) figures for the annual SZJA return, from the revenue credited in
     * [year]; the revenue's own issues are added to the result's. A year the rule book does not have
     * gets no figures, only the blocking rules-missing issue.
     */
    fun annualIncomeTax(
        profile: TaxpayerProfile,
        year: Int,
    ): AnnualIncomeTax {
        if (!ruleBook.has(year)) return AnnualIncomeTax(null, listOf(rulesMissingIssue(year)))
        val revenue = inputs.revenue(profile, firstDayOf(year), lastDayOf(year))
        val result = atalanyEngine.computeYear(profile, year, revenue.items)
        val form =
            ruleBook
                .forYear(year)
                .forms.value.annualIncomeTax
        return AnnualIncomeTax(AnnualIncomeTax.Figures(form, result), revenue.issues + result.issues)
    }

    /**
     * The yearly HIPA return with core's [HipaEngine] on the year's átalány revenue (banded method).
     * The advance paid is the owner's input: until it is recorded the return is blocked, with the
     * bank's HIPA payments of the year as a hint.
     */
    fun computeHipa(
        profile: TaxpayerProfile,
        profileVersion: Int,
        period: FilingPeriod,
    ): ComputedFiling {
        val year = period.start.year
        val issues = period.issues.toMutableList()
        val deadline = deadline(profile, period)
        if (!ruleBook.has(year)) return rulesMissing(period, year, profileVersion, issues, deadline)
        val revenue = inputs.revenue(profile, firstDayOf(year), lastDayOf(year))
        issues += revenue.issues
        val atalany = atalanyEngine.computeYear(profile, year, revenue.items)
        issues += atalany.issues
        val advancePaid = hipaAdvancePaid(profile, year, issues)
        val hipa =
            hipaEngine.compute(
                profile,
                HipaInput(year, atalany.revenueTotal, HipaMethod.BANDED, Forint.of(advancePaid), refundRequested = false),
            )
        issues += hipa.issues
        val provisional =
            (atalany.provisionalInputs + hipa.provisionalInputs).distinct() +
                listOfNotNull(if (deadline?.second == true) WORKING_DAYS_PROVISIONAL else null)
        val payments = hipaPayments(hipa, year, issues)
        val result =
            mapOf(
                "form" to
                    ruleBook
                        .forYear(year)
                        .forms.value.localBusinessTax,
                "hipa" to HipaSnapshot.of(hipa),
                "revenueTotal" to atalany.revenueTotal.amount,
            )
        val hashInput =
            mapOf(
                "kind" to period.kind,
                "start" to period.start,
                "end" to period.end,
                "profileVersion" to profileVersion,
                "revenue" to revenue.items.map(RevenueItemSnapshot::of),
                "advancePaid" to advancePaid,
                "provisional" to provisional,
            )
        return computed(
            period,
            issues,
            provisional,
            deadline?.first,
            Outcome(hipa.returnRequired, result, hashInput, hipa.payable.amount, payments, revenue.invoiceIds),
        )
    }

    /**
     * The HIPA advance paid for [year] as the owner recorded it; none in the first year. Unrecorded
     * otherwise, it blocks the return with the bank's HIPA payments of the year as a hint.
     */
    private fun hipaAdvancePaid(
        profile: TaxpayerProfile,
        year: Int,
        issues: MutableList<Issue>,
    ): BigDecimal {
        val recorded = hipaAdvances.paid(year)
        if (recorded != null) return recorded
        if (profile.businessStart.year == year) return BigDecimal.ZERO
        val fromBank =
            bank
                .bookedUntil(lastDayOf(year))
                .filter { it.bookedAt.year == year && it.category == BankCategory.TAX_PAYMENT && it.taxType == TaxType.HIPA }
        issues +=
            if (fromBank.isEmpty()) {
                issue("HIPA_ADVANCE_PAID_UNKNOWN", blocking = true, "year" to year, variant = "noBankPayments")
            } else {
                val payments =
                    fromBank.joinToString {
                        "${it.bookedAt.toLocalDate()} ${it.amount.amount.negate().toPlainString()} ${it.amount.currency.code}"
                    }
                issue("HIPA_ADVANCE_PAID_UNKNOWN", blocking = true, "year" to year, "payments" to payments, variant = "bankPayments")
            }
        return BigDecimal.ZERO
    }

    /** The transfer to the one municipality the HIPA is due to; several block the return. */
    private fun hipaPayments(
        hipa: HipaResult,
        year: Int,
        issues: MutableList<Issue>,
    ): List<Payment> {
        val share = hipa.shares.singleOrNull()
        return when {
            !hipa.payable.isPositive -> {
                emptyList()
            }

            share != null -> {
                listOf(
                    Payment(
                        Catalog.text("payment.label.HIPA", "municipality" to share.municipality.name),
                        // NAV publishes no HIPA account: the payee is the municipality's own collection account,
                        // named in Hungarian as banks list it.
                        "${share.municipality.name} önkormányzat iparűzésiadó-beszedési számlája",
                        hipa.payable.amount,
                        reference(),
                        TaxType.HIPA,
                    ),
                )
            }

            else -> {
                issues += issue("HIPA_SEVERAL_MUNICIPALITIES", blocking = true, "year" to year)
                emptyList()
            }
        }
    }

    /** What one engine run produced, before it becomes a [ComputedFiling]. */
    private data class Outcome(
        val required: Boolean,
        val result: Map<String, Any?>,
        val hashInput: Any,
        val payable: BigDecimal?,
        val payments: List<Payment>,
        val inputInvoiceIds: List<InvoiceId> = emptyList(),
    )

    private fun computed(
        period: FilingPeriod,
        issues: List<Issue>,
        provisional: List<String>,
        deadline: LocalDate?,
        outcome: Outcome,
    ): ComputedFiling {
        val distinctIssues = IssueAggregation.aggregate(issues)
        return ComputedFiling(
            kind = period.kind,
            periodStart = period.start,
            periodEnd = period.end,
            required = outcome.required,
            result = outcome.result,
            // Issues are part of the inputs: data that arrives unusable (an unclassified invoice) changes
            // no engine input, yet must replace an approvable version with a blocked one.
            inputsHash = sha256Hex(json.write(mapOf("inputs" to outcome.hashInput, "issues" to distinctIssues)).toByteArray()),
            resultHash =
                sha256Hex(
                    json
                        .write(
                            mapOf(
                                "result" to outcome.result,
                                "issues" to distinctIssues,
                                "payments" to outcome.payments,
                                "required" to outcome.required,
                            ),
                        ).toByteArray(),
                ),
            issues = distinctIssues,
            provisionalInputs = provisional,
            deadline = deadline,
            payableHuf = outcome.payable,
            payments = outcome.payments,
            inputInvoiceIds = outcome.inputInvoiceIds,
        )
    }

    /** Core's obligation calendar deadline for this filing, and whether it is provisional. */
    private fun deadline(
        profile: TaxpayerProfile,
        period: FilingPeriod,
    ): Pair<LocalDate, Boolean>? =
        deadlines.forFiling(profile, period.kind, period.start, period.end)?.let { it.deadline to it.provisional }

    companion object {
        const val HISTORY_YEARS = 6

        /** The provisional input of a deadline computed without a published working-day calendar, named like the rule book's. */
        private const val WORKING_DAYS_PROVISIONAL = "workingDays (deadline)"
    }
}

/** Why the previous VAT period's carried-forward amount (row 86) is unknown; it blocks the period. */
class CarryForwardUnknown(
    variant: String,
    vararg params: Pair<String, Any?>,
) : RuntimeException() {
    val issue: Issue = issue("CARRY_FORWARD_UNKNOWN", blocking = true, params.asList(), variant = variant)

    override val message: String get() = issue.message
}
