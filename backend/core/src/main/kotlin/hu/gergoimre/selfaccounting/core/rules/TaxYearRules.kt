package hu.gergoimre.selfaccounting.core.rules

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.time.WorkCalendarYear
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.MonthDay

/** Form codes for one tax year: periods in 2026 use 2665, 2658, 26A60; the 2026 annual returns are 26SZJA, 26HIPAK. */
data class FormCodes(
    val vatReturn: String,
    val recapitulativeStatement: String,
    val contributionsReturn: String,
    val annualIncomeTax: String,
    val localBusinessTax: String,
)

/**
 * One version of an ÁNYK form template (`.tem.enyk`) whose field ids (eazon) an importable XML may
 * use. An export is built against exactly one version: when NAV publishes another, the field ids
 * must be compared again before the rule book names it.
 */
data class AnykTemplate(
    /** The form, e.g. `2665`. */
    val form: String,
    /** The template file, e.g. `NAV_2665_2_0.tem.enyk`. */
    val template: String,
    val version: String,
    val published: LocalDate,
    /** Where the field ids come from, e.g. NAV's field-id table with its date. */
    val fieldIds: String,
)

/**
 * One Hungarian VAT rate and the '65 return rows filled at it: a domestic sale ([saleRow]), a domestic
 * purchase ([purchaseRow]) and the tax payable on an intra-Community acquisition of goods ([acquisitionRow]).
 */
data class VatRate(
    val rate: BigDecimal,
    val saleRow: String,
    val purchaseRow: String,
    val acquisitionRow: String,
)

/** The Hungarian VAT rates of one year; [general] is the rate of Áfa tv. 82. § (1) and one of [rates]. */
data class VatRates(
    val general: BigDecimal,
    val rates: List<VatRate>,
) {
    fun of(rate: BigDecimal): VatRate? = rates.firstOrNull { it.rate.compareTo(rate) == 0 }

    fun isKnown(rate: BigDecimal): Boolean = of(rate) != null
}

/** NAV collection accounts (befizetési számlák). */
data class NavAccounts(
    val personalIncomeTax: String,
    val socialSecurityContribution: String,
    val socialContributionTax: String,
    val vat: String,
)

/** Htv. 39/A. § banded base for the simplified local business tax: revenue up to [revenueUpTo] gives [base]. */
data class HipaBand(
    val revenueUpTo: Money,
    val base: Money,
)

/**
 * Art. 2. melléklet I. B) 3.1.3: a taxpayer files VAT yearly only if, in the second preceding year, the
 * (annualised) elszámolandó adó regardless of sign stayed below [netVatBelow] and the VAT-exclusive
 * sales did not exceed [salesAtMost], and it has no közösségi adószám.
 */
data class VatAnnualFilingLimits(
    val netVatBelow: Money,
    val salesAtMost: Money,
)

/**
 * Statutory filing and payment days for the obligations of one tax year (the year the period belongs
 * to). A day that is not a working day moves to the next working day ([hu.gergoimre.selfaccounting.core.time.WorkingDays]).
 */
data class FilingDeadlines(
    /** Monthly and quarterly VAT return and payment: this day of the month after the period. */
    val periodicVatDayOfMonth: Int,
    /** Annual VAT return and payment, in the year after the tax year. */
    val annualVat: MonthDay,
    /** 2658 return and the SZJA advance, TB and szocho payments: this day of the month after the quarter. */
    val contributionsDayOfMonth: Int,
    /** Annual SZJA return and payment, in the year after the tax year. */
    val annualIncomeTax: MonthDay,
    /** Banded HIPA: the return and difference for the tax year, in the next year, and the advance in the tax year. */
    val localBusinessTax: MonthDay,
)

/**
 * Kamarai hozzájárulás for one year: [amount] due by [dueDate]; a business starting later in the year
 * pays within [startUpDueWorkingDays] working days of registration.
 */
data class ChamberFee(
    val amount: Money,
    val dueDate: LocalDate,
    val startUpDueWorkingDays: Int,
)

/**
 * Where and when a buyer adds back the VAT it deducted on a purchase invoice that is later cancelled
 * (Áfa tv. 153/C. § (1) a)): as a payable-increasing item on [row] of the VAT return, in the period in
 * which the cancelling invoice is at the buyer's disposal, but no later than the period containing
 * day [latestDayOfNextMonth] of the month after the cancelling invoice's issue month.
 */
data class PurchaseStornoCorrection(
    val row: String,
    val latestDayOfNextMonth: Int,
) {
    /**
     * The day whose VAT period carries the correction of a cancelling invoice issued on [issueDate] and
     * at the buyer's disposal on [availableOn].
     */
    fun correctionDay(
        issueDate: LocalDate,
        availableOn: LocalDate,
    ): LocalDate = minOf(availableOn, issueDate.plusMonths(1).withDayOfMonth(latestDayOfNextMonth))
}

/**
 * Every figure the engines need for one calendar year, each with its source and certainty.
 * Derived figures ([taxFreeIncome], [atalanyRevenueCap]) inherit the certainty of their inputs.
 */
data class TaxYearRules(
    val year: Int,
    /** Monthly minimum wage (minimálbér). */
    val minimumWage: Sourced<Money>,
    /**
     * Monthly guaranteed wage minimum (garantált bérminimum), the minimum base when the main activity needs a
     * secondary qualification.
     */
    val guaranteedMinimumWage: Sourced<Money>,
    /** Átalányköltség-hányadok allowed this year; the general one is the first. */
    val costRatios: Sourced<List<BigDecimal>>,
    val personalIncomeTaxRate: Sourced<BigDecimal>,
    val socialSecurityContributionRate: Sourced<BigDecimal>,
    val socialContributionTaxRate: Sourced<BigDecimal>,
    val vatRates: Sourced<VatRates>,
    /** Alanyi adómentesség upper limit for domestic supplies (Áfa tv. 188. § (2)). */
    val vatSmallBusinessExemptionThreshold: Sourced<Money>,
    /** Yearly net VAT payable at or above which filing becomes monthly (Art. 2. melléklet I. B) 3.1). */
    val vatMonthlyFilingThreshold: Sourced<Money>,
    val vatAnnualFilingLimits: Sourced<VatAnnualFilingLimits>,
    /**
     * Days within which a forced exit from alanyi adómentesség must be reported: Áfa tv. 192. § (2)
     * sends it to the general change-notification rules.
     */
    val vatExemptionExitNoticeDays: Sourced<Int>,
    val hipaBands: Sourced<List<HipaBand>>,
    /** Null value: no chamber fee is payable in this year. */
    val chamberFee: Sourced<ChamberFee?>,
    val deadlines: Sourced<FilingDeadlines>,
    val forms: Sourced<FormCodes>,
    /**
     * The ÁNYK template in force for a form, by form code; a form without an entry has no confirmed
     * template, so no importable XML is offered for it.
     */
    val anykTemplates: Map<String, Sourced<AnykTemplate>>,
    val navAccounts: Sourced<NavAccounts>,
    val workCalendar: WorkCalendarYear,
    /** Only a VAT return holding a purchase storno's correction depends on it, so it is not in [provisionalInputs]. */
    val purchaseStornoCorrection: Sourced<PurchaseStornoCorrection>,
) {
    val generalCostRatio: BigDecimal get() = costRatios.value.first()

    /** Adómentes jövedelemrész: half of the yearly minimum wage (Szja tv. 1. melléklet 4.48). */
    val taxFreeIncome: Sourced<Money>
        get() = derived(minimumWage.value.times(MONTHS).div(2, 0, RoundingMode.HALF_UP), minimumWage)

    /** Átalányadó revenue cap: ten times the yearly minimum wage (Szja tv. 50. §). */
    val atalanyRevenueCap: Sourced<Money>
        get() = derived(minimumWage.value.times(REVENUE_CAP_MINIMUM_WAGES), minimumWage)

    /**
     * Monthly minimum contribution base for a main-job (főállású) sole trader, the same for TB járulék
     * and szocho. Szocho's former 112.5% multiplier was abolished from 2026-01-01 (Szocho tv. 8. § (3);
     * NAV 03 and 100, 2026: "2026. január 1-jétől nem kell alkalmazni a 112,5 százalékos szorzót"),
     * so one base is correct for 2026 onwards. A másodállású EV has no minimum base at all. See
     * research_notes/…/jarulekok_szocho.md.
     */
    fun mainJobMinimumBase(needsSecondaryQualification: Boolean): Sourced<Money> =
        if (needsSecondaryQualification) guaranteedMinimumWage else minimumWage

    /** Every input this year's results depend on that is not yet confirmed. */
    fun provisionalInputs(): List<String> =
        buildList {
            fun check(
                name: String,
                s: Sourced<*>,
            ) {
                if (s.isProvisional) add("$name (${s.source})")
            }
            check("minimumWage", minimumWage)
            check("guaranteedMinimumWage", guaranteedMinimumWage)
            check("costRatios", costRatios)
            check("personalIncomeTaxRate", personalIncomeTaxRate)
            check("socialSecurityContributionRate", socialSecurityContributionRate)
            check("socialContributionTaxRate", socialContributionTaxRate)
            check("vatRates", vatRates)
            check("vatSmallBusinessExemptionThreshold", vatSmallBusinessExemptionThreshold)
            check("vatMonthlyFilingThreshold", vatMonthlyFilingThreshold)
            check("vatAnnualFilingLimits", vatAnnualFilingLimits)
            check("hipaBands", hipaBands)
            check("deadlines", deadlines)
            // vatExemptionExitNoticeDays and chamberFee are left out on purpose: no return amount depends
            // on them, so they must not mark this year's filings as provisional. Their users (calendar,
            // signals) check their certainty directly.
            check("forms", forms)
            check("navAccounts", navAccounts)
        }

    private fun derived(
        value: Money,
        from: Sourced<*>,
    ): Sourced<Money> = Sourced(value, from.certainty, "derived from ${from.source}")

    private companion object {
        const val MONTHS = 12

        /** Ten times the yearly minimum wage. */
        const val REVENUE_CAP_MINIMUM_WAGES = 120
    }
}
