package hu.gergoimre.selfaccounting.core.calendar

import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.time.DateRange
import java.time.LocalDate

/** [label] is the name shown to the owner (catalog key `obligation.kind.<name>`). */
enum class ObligationKind(
    val label: Text,
) {
    /** '65 ÁFA-bevallás (2665, 2765) and the VAT payment. */
    VAT_RETURN(Template("obligation.kind.VAT_RETURN", "VAT return and payment").text()),

    /** A60 összesítő nyilatkozat, filed with the VAT return cadence (Áfa tv. 4/A. sz. melléklet I. 2.). */
    EU_RECAPITULATIVE_STATEMENT(Template("obligation.kind.EU_RECAPITULATIVE_STATEMENT", "Recapitulative statement (A60)").text()),

    /** '58 bevallás with the SZJA advance, TB járulék and szocho payments. */
    CONTRIBUTIONS_RETURN(
        Template(
            "obligation.kind.CONTRIBUTIONS_RETURN",
            "Contributions return and payment of the personal income tax (SZJA) advance, social security (TB) and social contribution " +
                "tax (szocho)",
        ).text(),
    ),

    /** Annual SZJA return (26SZJA) and the difference payment. */
    ANNUAL_INCOME_TAX_RETURN(Template("obligation.kind.ANNUAL_INCOME_TAX_RETURN", "Annual personal income tax (SZJA) return").text()),

    /** Banded HIPA: advance equal to the previous year's tax (Htv. 39/A. § (9)). */
    LOCAL_BUSINESS_TAX_ADVANCE(Template("obligation.kind.LOCAL_BUSINESS_TAX_ADVANCE", "Local business tax (HIPA) advance").text()),

    /** HIPAK return and the difference payment. */
    LOCAL_BUSINESS_TAX_RETURN(Template("obligation.kind.LOCAL_BUSINESS_TAX_RETURN", "Local business tax (HIPA) return and balance").text()),

    /** Kamarai hozzájárulás. */
    CHAMBER_FEE(Template("obligation.kind.CHAMBER_FEE", "Chamber fee").text()),

    /** Optional: notify NAV of choosing or leaving alanyi adómentesség for the next year (Áfa tv. 192. § (2)). */
    VAT_EXEMPTION_DECISION(Template("obligation.kind.VAT_EXEMPTION_DECISION", "Small business VAT exemption declaration").text()),

    /** Owner task: upload the month's bank statement. */
    BANK_STATEMENT_UPLOAD(Template("obligation.kind.BANK_STATEMENT_UPLOAD", "Upload the bank statement").text()),

    /** Owner task: upload the quarter's export of each account with quarterly statements (BinX). */
    QUIET_ACCOUNT_CHECK(Template("obligation.kind.QUIET_ACCOUNT_CHECK", "Upload the quarterly bank statement").text()),

    /** Owner task: go through the year-change checklist. */
    YEAR_CHANGE_CHECKLIST(Template("obligation.kind.YEAR_CHANGE_CHECKLIST", "Year-change checklist").text()),
}

/** What a conditional obligation depends on; the app decides it from the period's data. [description] is shown to the owner. */
enum class ObligationCondition(
    val description: Text,
) {
    EU_TRADE_IN_PERIOD(
        Template(
            "obligation.condition.EU_TRADE_IN_PERIOD",
            "Only if the period had an EU service supplied or received, or goods acquired from another member state " +
                "(VAT Act, Annex 4/A, I. 8.)",
        ).text(),
    ),
    SELF_ASSESSED_OR_EU_TRADE(
        Template(
            "obligation.condition.SELF_ASSESSED_OR_EU_TRADE",
            "Under the small business VAT exemption, only if the month had self-assessed VAT or an EU transaction " +
                "(VAT Act § 257; monthly frequency: Tax Procedure Act, Annex 2, I. B) 3.4)",
        ).text(),
    ),
    HIPA_TAX_EXCEEDS_ADVANCE_OR_REFUND(
        Template(
            "obligation.condition.HIPA_TAX_EXCEEDS_ADVANCE_OR_REFUND",
            "Only if the annual tax is more than the advance paid, or a refund is needed (Local Tax Act § 39/A (8))",
        ).text(),
    ),
    VAT_EXEMPTION_CHANGE_WANTED(
        Template(
            "obligation.condition.VAT_EXEMPTION_CHANGE_WANTED",
            "Only if you want to change the small business VAT exemption for the next year (VAT Act § 192 (2))",
        ).text(),
    ),
}

/** Null [condition] means the obligation stands regardless of the period's data. */
data class Requirement(
    val condition: ObligationCondition?,
) {
    val isConditional: Boolean get() = condition != null

    companion object {
        val UNCONDITIONAL = Requirement(null)

        fun onlyIf(condition: ObligationCondition) = Requirement(condition)
    }
}

enum class TaxType {
    VAT,
    PERSONAL_INCOME_TAX,
    SOCIAL_SECURITY_CONTRIBUTION,
    SOCIAL_CONTRIBUTION_TAX,
    LOCAL_BUSINESS_TAX,
    CHAMBER_FEE,
}

/**
 * Where a payment for an obligation goes. [account] is null when the rule book does not hold it (the
 * municipality's HIPA account, the chamber's account); [note] says what to look up.
 */
data class PaymentInfo(
    val taxType: TaxType,
    val account: String?,
    val note: Text,
)

data class Obligation(
    val kind: ObligationKind,
    val period: DateRange,
    val formCode: String?,
    /** The day the law names, before the working-day shift. */
    val nominalDueDate: LocalDate,
    /** The last day to act: [nominalDueDate] moved to the next working day for legal deadlines. */
    val deadline: LocalDate,
    val requirement: Requirement,
    val payments: List<PaymentInfo>,
    val legalBasis: String,
    /** Why the deadline or form code may still change (swap decree missing, form code by convention). */
    val provisionalReasons: List<Text>,
    /** An owner routine of this app rather than a legal obligation; its date is not shifted. */
    val ownerTask: Boolean,
) {
    val provisional: Boolean get() = provisionalReasons.isNotEmpty()

    /** Stable identity across recomputations, used to mark it done and to dedupe reminders. */
    val key: String get() = "$kind:${period.start}..${period.end}"
}

data class ObligationCalendarResult(
    val obligations: List<Obligation>,
    val issues: List<Issue>,
) {
    val isBlocked: Boolean get() = issues.any { it.blocking }
}
