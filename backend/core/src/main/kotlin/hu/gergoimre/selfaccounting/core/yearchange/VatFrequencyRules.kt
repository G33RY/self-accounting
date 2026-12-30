package hu.gergoimre.selfaccounting.core.yearchange

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.rules.TaxYearRules
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Year

/**
 * One year's VAT totals that decide the filing frequency (Art. 2. melléklet I. B) 3.1).
 * [netVat] is the elszámolandó adó: payable VAT minus the deductible input VAT claimed in the year,
 * signed. [sales] is the VAT-exclusive consideration of the year's supplies under the Áfa tv.
 * [registeredDays] are the days of the year the taxpayer was registered, used to annualise a short year.
 */
data class VatYearFigures(
    val year: Int,
    val netVat: Money,
    val sales: Money,
    val registeredDays: Int,
) {
    init {
        require(registeredDays in 1..Year.of(year).length()) { "registeredDays must be 1..${Year.of(year).length()}, was $registeredDays" }
    }

    val annualisedNetVat: Money get() = annualise(netVat)
    val annualisedSales: Money get() = annualise(sales)

    private fun annualise(amount: Money): Money {
        val yearLength = Year.of(year).length()
        if (registeredDays == yearLength) return amount
        return (amount * yearLength).div(registeredDays, 0, RoundingMode.HALF_UP)
    }
}

/**
 * The frequency a rule gives, with the rule that gave it; null [frequency] means it cannot be decided.
 * [reason] is shown to the owner; [point] is the rule's place in Art. 2. melléklet I. B).
 */
data class FrequencyDecision(
    val frequency: VatFilingFrequency?,
    val reason: Text,
    val point: String,
) {
    /** The rule's citation for the record, as the rule book cites its sources. */
    val citation: String get() = "Art. 2. melléklet I. B) $point"

    /** The rule cited in the reader's language: "Tax Procedure Act, Annex 2, I. B) 3.1.5" / "Art. 2. melléklet I. B) 3.1.5". */
    val legalBasis: Text get() = Template("vatFrequency.legalBasis", "Tax Procedure Act, Annex 2, I. B) {point}").text("point" to point)
}

/**
 * VAT filing frequency of a standard (áfakörös) taxpayer, from the Art. 2. melléklet I. B) 3.1 text
 * read on Jogtár on 2026-12-27. An alanyi adómentes taxpayer always files monthly when it files at all
 * (3.4); that case is the caller's.
 */
object VatFrequencyRules {
    /**
     * The frequency for [targetYear]. [registrationYear] is the year a taxpayer without a legal
     * predecessor registered (a sole trader always starts without one), [secondPreceding] the figures
     * of `targetYear - 2`, [rules] the rule book holding the thresholds.
     */
    fun forYear(
        targetYear: Int,
        rules: TaxYearRules,
        registrationYear: Int,
        secondPreceding: VatYearFigures?,
        hasEuVatNumber: Boolean,
    ): FrequencyDecision {
        if (targetYear == registrationYear || targetYear == registrationYear + 1) {
            return FrequencyDecision(
                VatFilingFrequency.MONTHLY,
                Template(
                    "vatFrequency.reason.newTaxpayer",
                    "Started without a legal predecessor in {year}: a monthly filer in the year of registration and the year after",
                ).text("year" to registrationYear),
                "3.1.13",
            )
        }
        if (secondPreceding == null || secondPreceding.year != targetYear - 2) {
            return FrequencyDecision(
                null,
                Template("vatFrequency.reason.figuresMissing", "The net VAT payable and sales of {year} are missing")
                    .text("year" to targetYear - 2),
                "3.1.2–3.1.3",
            )
        }
        return fromSecondPrecedingYear(secondPreceding, rules, hasEuVatNumber)
    }

    /** The frequency the figures of the second preceding year give (3.1.1–3.1.3). */
    private fun fromSecondPrecedingYear(
        secondPreceding: VatYearFigures,
        rules: TaxYearRules,
        hasEuVatNumber: Boolean,
    ): FrequencyDecision {
        val netVat = secondPreceding.annualisedNetVat
        val monthly = rules.vatMonthlyFilingThreshold.value
        if (netVat.isPositive && netVat >= monthly) {
            return FrequencyDecision(
                VatFilingFrequency.MONTHLY,
                Template(
                    "vatFrequency.reason.monthlyThreshold",
                    "The annualised net VAT payable of {year} ({netVat#huf}) reaches {threshold#huf}",
                ).text("year" to secondPreceding.year, "netVat" to netVat, "threshold" to monthly),
                "3.1.2",
            )
        }
        val limits = rules.vatAnnualFilingLimits.value
        if (netVat.abs() < limits.netVatBelow && secondPreceding.annualisedSales <= limits.salesAtMost && !hasEuVatNumber) {
            return FrequencyDecision(
                VatFilingFrequency.ANNUAL,
                Template(
                    "vatFrequency.reason.annual",
                    "The annualised net VAT payable of {year} ({netVat#huf}) is below {netVatBelow#huf}, " +
                        "sales are at most {salesAtMost#huf}, and there is no EU VAT number",
                ).text(
                    "year" to secondPreceding.year,
                    "netVat" to netVat,
                    "netVatBelow" to limits.netVatBelow,
                    "salesAtMost" to limits.salesAtMost,
                ),
                "3.1.3",
            )
        }
        return FrequencyDecision(
            VatFilingFrequency.QUARTERLY,
            if (hasEuVatNumber && netVat.abs() < limits.netVatBelow) {
                Template(
                    "vatFrequency.reason.quarterlyEuNumber",
                    "With an EU VAT number the return cannot be annual, so it is quarterly",
                ).text()
            } else {
                Template("vatFrequency.reason.quarterlyDefault", "Quarterly filing is the default").text()
            },
            "3.1.1",
        )
    }

    /**
     * A switch the year-to-date figures force inside the current year, or null. Quarterly or annual
     * moves to monthly once the positive elszámolandó adó reaches the monthly threshold (3.1.5, 3.1.6);
     * annual moves to quarterly once it reaches the annual limit, sales exceed the sales limit, or a
     * közösségi adószám is issued (3.1.4).
     */
    fun inYearSwitch(
        current: VatFilingFrequency,
        rules: TaxYearRules,
        netVatYearToDate: Money,
        salesYearToDate: Money,
        hasEuVatNumber: Boolean,
    ): FrequencyDecision? {
        val monthly = rules.vatMonthlyFilingThreshold.value
        val limits = rules.vatAnnualFilingLimits.value
        val reachesMonthly = netVatYearToDate.isPositive && netVatYearToDate >= monthly
        return when {
            current == VatFilingFrequency.QUARTERLY && reachesMonthly -> {
                FrequencyDecision(
                    VatFilingFrequency.MONTHLY,
                    Template(
                        "vatFrequency.switch.quarterlyToMonthly",
                        "The net VAT payable since the start of the year ({netVat#huf}) has reached {threshold#huf}: " +
                            "monthly returns from the next month",
                    ).text("netVat" to netVatYearToDate, "threshold" to monthly),
                    "3.1.5",
                )
            }

            current == VatFilingFrequency.ANNUAL && reachesMonthly -> {
                FrequencyDecision(
                    VatFilingFrequency.MONTHLY,
                    Template(
                        "vatFrequency.switch.annualToMonthly",
                        "The net VAT payable since the start of the year ({netVat#huf}) has reached {threshold#huf}: " +
                            "one return from the start of the year to the end of the quarter, then monthly",
                    ).text("netVat" to netVatYearToDate, "threshold" to monthly),
                    "3.1.6",
                )
            }

            current == VatFilingFrequency.ANNUAL &&
                (netVatYearToDate >= limits.netVatBelow || salesYearToDate > limits.salesAtMost || hasEuVatNumber) -> {
                FrequencyDecision(
                    VatFilingFrequency.QUARTERLY,
                    if (hasEuVatNumber) {
                        Template(
                            "vatFrequency.switch.annualToQuarterly.euNumber",
                            "The conditions of annual filing no longer hold " +
                                "(net VAT payable {netVat#huf}, sales {sales#huf}, EU VAT number: yes): " +
                                "one return from the start of the year to the end of the quarter, then quarterly",
                        )
                    } else {
                        Template(
                            "vatFrequency.switch.annualToQuarterly",
                            "The conditions of annual filing no longer hold " +
                                "(net VAT payable {netVat#huf}, sales {sales#huf}, EU VAT number: no): " +
                                "one return from the start of the year to the end of the quarter, then quarterly",
                        )
                    }.text("netVat" to netVatYearToDate, "sales" to salesYearToDate),
                    "3.1.4",
                )
            }

            else -> {
                null
            }
        }
    }
}
