package hu.gergoimre.selfaccounting.core.rules

import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text

/**
 * How the owner reads a provisional input: its name in plain words. The stored entry
 * ("minimumWage (source)", see [TaxYearRules.provisionalInputs]) keeps its rule-book source for the
 * record; the source is a research note, never shown to the owner.
 */
object ProvisionalInputs {
    private val NAMES =
        listOf(
            Template("provisional.forms", "form codes"),
            Template("provisional.navAccounts", "NAV account numbers"),
            Template("provisional.minimumWage", "minimum wage"),
            Template("provisional.guaranteedMinimumWage", "guaranteed minimum wage"),
            Template("provisional.costRatios", "cost ratios"),
            Template("provisional.personalIncomeTaxRate", "personal income tax rate"),
            Template("provisional.socialSecurityContributionRate", "social security contribution rate"),
            Template("provisional.socialContributionTaxRate", "social contribution tax (szocho) rate"),
            Template("provisional.vatSmallBusinessExemptionThreshold", "small business VAT exemption threshold"),
            Template("provisional.vatMonthlyFilingThreshold", "monthly VAT filing threshold"),
            Template("provisional.vatAnnualFilingLimits", "annual VAT filing limits"),
            Template("provisional.hipaBands", "local business tax (HIPA) bands"),
            Template("provisional.deadlines", "deadlines"),
            Template("provisional.purchaseStornoCorrection", "VAT correction of a cancelled purchase"),
            Template("provisional.workingDays", "working days of the deadline"),
            Template("provisional.workCalendar", "work calendar"),
        ).associateBy { it.key.removePrefix("provisional.") }
    private val OTHER = Template("provisional.other", "{name}")

    /** [input]'s name in plain words; a name this version does not know (stored by another) is shown as it is, without its source. */
    fun label(input: String): Text {
        val name = input.substringBefore("(").trim()
        return NAMES[name]?.text() ?: OTHER.text("name" to name)
    }
}
