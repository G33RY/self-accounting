package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import java.time.LocalDate

/** What an invoice bills, which decides the Áfa tv. 55–59. § rule for its supply date. */
enum class BillingKind {
    /** One supply, completed on one day (55. § (1), 56. §). */
    ONE_OFF,

    /** A consideration set for a period: a subscription, a rental, metered usage (58. § (1)). */
    PERIODIC,

    /** Paid before the supply (előleg, 59. §). */
    PREPAYMENT,
}

/** The period a [BillingKind.PERIODIC] invoice bills, both days included. */
data class BillingPeriod(
    val start: LocalDate,
    val end: LocalDate,
)

/** What an invoice says about when its supply happened; [SupplyDates] makes its supply date of it. */
data class SupplyTerms(
    val number: String,
    val direction: InvoiceDirection,
    /** The partner's country (ISO 3166 alpha-2), as [InvoiceFacts.resolvedPartnerCountry] resolves it. */
    val partnerCountry: String?,
    val issueDate: LocalDate,
    /** The supply (teljesítés, date of supply) date printed on the invoice, if any. */
    val printedSupplyDate: LocalDate?,
    val paymentDueDate: LocalDate?,
    /** Null while nobody read or set it. */
    val billingKind: BillingKind?,
    val billingPeriod: BillingPeriod?,
    /** The day the invoice was paid, when known. */
    val paidDate: LocalDate?,
    /** The supply date the owner set by hand, which wins over the rules. */
    val ownerDate: LocalDate?,
    /**
     * The owner's decision that this supplier's invoices fall due on their issue date (they pay when
     * it is issued): the issue date is the due date of an invoice that prints none and has none the
     * owner entered. The owner states it; it is never assumed.
     */
    val dueOnIssue: Boolean = false,
    /**
     * The period each line item bills, as printed, null for a line printing none; read for an invoice
     * whose lines bill different periods. They decide only while [billingPeriod] is unknown.
     */
    val linePeriods: List<BillingPeriod?> = emptyList(),
    /**
     * Every line is import VAT a customs authority set in this decision (Áfa tv. 155. §): it bills no
     * supply, and its date is the one its deduction may be claimed on ([SupplyDateRule.CUSTOMS_DECISION]).
     */
    val customsDecision: Boolean = false,
)

/** Which rule decided an invoice's supply date. */
enum class SupplyDateRule {
    /** The issuer, who owes the VAT, printed the supply date (Áfa tv. 169. § g)). */
    ISSUER_PRINTED,

    /** The issuer printed no separate supply date, so it is the issue date (169. § g)). */
    ISSUER_ISSUE_DATE,

    /** A one-off supply: the completion date printed (55. § (1), 56. §). */
    ONE_OFF_PRINTED,

    /** A one-off supply from an EU supplier that printed no separate supply date (VAT Directive Art. 226 (7)). */
    ONE_OFF_ISSUE_DATE,

    /** 58. § (1): the last day of the billed period. */
    PERIOD_END,

    /** 58. § (1a) a): issued and due before the period ends, so the issue date. */
    PERIOD_ISSUE_DATE,

    /** 58. § (1a) b): due after the period ends, so the due date. */
    PERIOD_DUE_DATE,

    /** 58. § (1a) b): due more than 60 days after the period ends, so the 60th day after it. */
    PERIOD_DUE_DATE_CAPPED,

    /** 59. § (1), (3): a prepayment, taxed when paid. */
    PREPAYMENT,

    /** 59. § (1), (3): paid before the supply date the rules give, so the payment is an advance. */
    PAID_BEFORE_SUPPLY,

    /** The lines bill different periods, so the whole invoice takes the supply date printed on it (the owner's decision). */
    LINE_PERIODS_PRINTED,

    /** The lines bill different periods and no supply date is printed, so the whole invoice takes its issue date (the owner's decision). */
    LINE_PERIODS_ISSUE_DATE,

    /** The owner set the date by hand. */
    OWNER,

    /** Import VAT of a customs decision: the decision's day, or the later day the tax was paid (127. § (1) c)). */
    CUSTOMS_DECISION,
}

/** An invoice's supply date, or why it cannot be determined. */
sealed interface SupplyDate {
    /**
     * [periodic]: an Áfa tv. 58. § supply, whose VAT base is converted at the issue date's rate
     * (80. § (1) b)); [prepayment]: taxed as an advance, converted at the payment date's rate
     * (80. § (1) a)). [basis] says which rule decided, for the owner. [dueOnIssue]: the period's
     * due date that decided is the issue date, by the owner's decision about the supplier
     * ([SupplyTerms.dueOnIssue]).
     */
    data class Determined(
        val date: LocalDate,
        val rule: SupplyDateRule,
        val basis: Text,
        val periodic: Boolean,
        val prepayment: Boolean,
        val dueOnIssue: Boolean = false,
    ) : SupplyDate {
        /**
         * [facts] with this supply date, so the VAT period and core's 80. § rate rule
         * ([hu.gergoimre.selfaccounting.core.fx.FxRules]) follow it.
         */
        fun applyTo(facts: InvoiceFacts): InvoiceFacts =
            facts.copy(
                taxPointDate = date,
                periodicSettlement = facts.periodicSettlement || periodic,
                items = if (prepayment) facts.items.map { it.copy(advance = true) } else facts.items,
            )
    }

    /** A blocking [issue]: the date is not guessed, the invoice stops every return it may belong to. [gap] says what is missing. */
    data class Undetermined(
        val issue: Issue,
        val gap: SupplyDateGap,
    ) : SupplyDate
}

/**
 * What an invoice's supply date waits for. [readable]: a reading of its document can supply it, as
 * the invoice prints it; the others are the owner's to settle.
 */
enum class SupplyDateGap(
    internal val case: String,
    val readable: Boolean,
) {
    /** What it bills: a one-off supply, a period or a prepayment. */
    KIND("kind", readable = true),

    /** The period billed. */
    PERIOD("period", readable = true),

    /** The period billed ends before it starts. */
    PERIOD_REVERSED("periodReversed", readable = false),

    /** The period billed is longer than 12 months (58. § (3) a)). */
    PERIOD_TOO_LONG("periodTooLong", readable = false),

    /** A period's payment due date (58. § (1a)). */
    DUE_DATE("dueDate", readable = true),

    /** A prepayment's payment day (59. § (1)). */
    PAID_DATE("paidDate", readable = true),

    /** A non-EU one-off supply's completion day (55. § (1)). */
    SUPPLY_DATE("supplyDate", readable = true),

    /** The day the import VAT a customs decision set was paid (127. § (1) c)); the decision does not print it. */
    IMPORT_VAT_PAID("importVatPaid", readable = false),
}

/**
 * The supply date (teljesítés) of an invoice: the one owner of the Áfa tv. 55–59. § rules in the app.
 *
 * An invoice of a Hungarian issuer, and every invoice the owner issued, carries the supply date its
 * issuer determined as the one owing the VAT; it is printed when it differs from the issue date
 * (169. § g)). A foreign supplier's invoice prints its own country's notion of the date, while the
 * owner owes the Hungarian VAT (140. § a)), so the owner's supply date is worked out here under
 * Hungarian law. 60. § (the invoice receipt rule) does not apply to those services (60. § (5)), so
 * the general rules do: 55–56. § for a one-off supply, 58. § for a period, 59. § for an advance.
 * Sources: Áfa tv. as in force 2026-12-01 (https://net.jogtar.hu/jogszabaly?docid=a0700127.tv;
 * unchanged on 2027-01-01 apart from 58. § (6), which concerns the OSS schemes only) and NAV's guide
 * "Időszakos elszámolású ügyletekre vonatkozó szabályozás változása".
 */
object SupplyDates {
    /** 58. § (1a) b): at the latest the 60th day after the period's last day. */
    const val DUE_DATE_CAP_DAYS = 60L

    /** 58. § (3): a period longer than this many months gets partial supply dates. */
    private const val MAX_PERIOD_MONTHS = 12L

    fun determine(terms: SupplyTerms): SupplyDate {
        if (terms.customsDecision) return customsDecision(terms)
        val issuerDetermined = terms.direction == InvoiceDirection.OUTBOUND || terms.partnerCountry?.uppercase() == "HU"
        if (issuerDetermined) return issuerDate(terms)
        val period = terms.billingPeriod
        val kind = terms.billingKind ?: if (period != null) BillingKind.PERIODIC else return unknown(terms, SupplyDateGap.KIND)
        return when (kind) {
            BillingKind.PREPAYMENT -> {
                prepayment(terms)
            }

            BillingKind.ONE_OFF -> {
                oneOff(terms)
            }

            BillingKind.PERIODIC -> {
                when {
                    period != null -> {
                        periodic(terms, period)
                    }

                    terms.linePeriods.isNotEmpty() -> {
                        terms.ownerDate?.let { ownerSet(it, periodic = true, prepayment = false) }
                            ?: LinePeriodSupplyDates.determine(terms, { periodic(terms, it) }) { unknown(terms, SupplyDateGap.PERIOD) }
                    }

                    else -> {
                        unknown(terms, SupplyDateGap.PERIOD)
                    }
                }
            }
        }
    }

    private fun issuerDate(terms: SupplyTerms): SupplyDate.Determined {
        val owner = terms.ownerDate
        val printed = terms.printedSupplyDate
        return when {
            owner != null -> ownerSet(owner, periodic = false, prepayment = false)
            printed != null -> determined(printed, SupplyDateRule.ISSUER_PRINTED)
            else -> determined(terms.issueDate, SupplyDateRule.ISSUER_ISSUE_DATE)
        }
    }

    /**
     * Import VAT is deducted with the customs decision and the proof that it was paid (Áfa tv. 120. § c),
     * 127. § (1) c) ca)): on the decision's day, or the payment day when that is later.
     */
    private fun customsDecision(terms: SupplyTerms): SupplyDate {
        terms.ownerDate?.let { return ownerSet(it, periodic = false, prepayment = false) }
        val paid = terms.paidDate ?: return unknown(terms, SupplyDateGap.IMPORT_VAT_PAID)
        return determined(maxOf(terms.issueDate, paid), SupplyDateRule.CUSTOMS_DECISION)
    }

    private fun prepayment(terms: SupplyTerms): SupplyDate {
        // 59. § (3): an advance for a 140. § a) service is taxed when paid, the VAT added on top.
        val paid = terms.paidDate ?: return unknown(terms, SupplyDateGap.PAID_DATE)
        terms.ownerDate?.let { return ownerSet(it, periodic = false, prepayment = true) }
        return determined(paid, SupplyDateRule.PREPAYMENT, prepayment = true)
    }

    private fun oneOff(terms: SupplyTerms): SupplyDate {
        terms.ownerDate?.let { return ownerSet(it, periodic = false, prepayment = false) }
        val printed = terms.printedSupplyDate
        val supply =
            when {
                printed != null -> determined(printed, SupplyDateRule.ONE_OFF_PRINTED)

                // The EU invoice rules print a supply date only where it differs from the issue date
                // (VAT Directive Art. 226 (7)); outside the EU no rule says so, so the date stays unknown.
                terms.partnerCountry?.let(
                    EuMemberStates::isMember,
                ) == true -> determined(terms.issueDate, SupplyDateRule.ONE_OFF_ISSUE_DATE)

                else -> return unknown(terms, SupplyDateGap.SUPPLY_DATE)
            }
        return paidBefore(terms, supply)
    }

    private fun periodic(
        terms: SupplyTerms,
        period: BillingPeriod,
    ): SupplyDate {
        val params = listOf("start" to period.start, "end" to period.end)
        // A printed or owner-entered due date always wins; the owner's word for the supplier fills only a gap.
        val dueFromDecision = terms.paymentDueDate == null && terms.dueOnIssue
        val due = terms.paymentDueDate ?: terms.issueDate.takeIf { dueFromDecision }
        val problem =
            when {
                period.end.isBefore(period.start) -> SupplyDateGap.PERIOD_REVERSED

                // 58. § (3) a): a 140. § a) service billed for over 12 months is also supplied, pro rata, on
                // each 31 December, which would split the invoice's amounts; that is not supported.
                !period.end.isBefore(period.start.plusMonths(MAX_PERIOD_MONTHS)) -> SupplyDateGap.PERIOD_TOO_LONG

                terms.ownerDate == null && due == null -> SupplyDateGap.DUE_DATE

                else -> null
            }
        if (problem != null) return unknown(terms, problem, params)
        terms.ownerDate?.let { return ownerSet(it, periodic = true, prepayment = false) }
        return periodSupply(terms, period, checkNotNull(due), params).copy(dueOnIssue = dueFromDecision)
    }

    /** 58. § (1), (1a): the supply date of a period whose payment falls due on [due]. */
    private fun periodSupply(
        terms: SupplyTerms,
        period: BillingPeriod,
        due: LocalDate,
        params: List<Pair<String, Any>>,
    ): SupplyDate.Determined {
        val capped = period.end.plusDays(DUE_DATE_CAP_DAYS)
        return when {
            // Under (1a) b) every due date is a supply date, so no payment can be an advance (NAV guide, VI).
            due.isAfter(capped) -> {
                determined(capped, SupplyDateRule.PERIOD_DUE_DATE_CAPPED, params, periodic = true)
            }

            due.isAfter(period.end) -> {
                determined(due, SupplyDateRule.PERIOD_DUE_DATE, params, periodic = true)
            }

            due.isBefore(period.end) && terms.issueDate.isBefore(period.end) -> {
                paidBefore(terms, determined(terms.issueDate, SupplyDateRule.PERIOD_ISSUE_DATE, params, periodic = true))
            }

            else -> {
                paidBefore(terms, determined(period.end, SupplyDateRule.PERIOD_END, params, periodic = true))
            }
        }
    }

    /**
     * 59. § (1), (3): money paid before the supply date is an advance, taxed on the day it was paid;
     * the invoice is paid in full (core matches only whole payments), so the whole VAT moves there.
     * Under 58. § this holds for (1) and (1a) a) (NAV guide, VI).
     */
    private fun paidBefore(
        terms: SupplyTerms,
        supply: SupplyDate.Determined,
    ): SupplyDate.Determined {
        val paid = terms.paidDate ?: return supply
        if (!paid.isBefore(supply.date)) return supply
        return SupplyDate.Determined(
            paid,
            SupplyDateRule.PAID_BEFORE_SUPPLY,
            Template(
                "supplyDate.rule.PAID_BEFORE_SUPPLY",
                "Paid on {paid}, before the supply date {supply} ({rule}): the payment is an advance, taxed when paid " +
                    "(VAT Act § 59 (1), (3))",
            ).text("paid" to paid, "supply" to supply.date, "rule" to supply.basis),
            periodic = supply.periodic,
            prepayment = true,
        )
    }

    private fun ownerSet(
        date: LocalDate,
        periodic: Boolean,
        prepayment: Boolean,
    ) = determined(date, SupplyDateRule.OWNER, periodic = periodic, prepayment = prepayment)

    private fun determined(
        date: LocalDate,
        rule: SupplyDateRule,
        params: List<Pair<String, Any>> = emptyList(),
        periodic: Boolean = false,
        prepayment: Boolean = false,
    ) = SupplyDate.Determined(date, rule, RULE_TEXTS.getValue(rule).text(params + ("date" to date)), periodic, prepayment)

    private fun unknown(
        terms: SupplyTerms,
        gap: SupplyDateGap,
        params: List<Pair<String, Any>> = emptyList(),
    ) = SupplyDate.Undetermined(UNKNOWN_TEXTS.getValue(gap.case).issue(true, params + ("number" to terms.number)), gap)

    private val RULE_TEXTS =
        mapOf(
            SupplyDateRule.ISSUER_PRINTED to
                Template("supplyDate.rule.ISSUER_PRINTED", "{date}: the supply date printed by the issuer (VAT Act § 169 g))"),
            SupplyDateRule.ISSUER_ISSUE_DATE to
                Template(
                    "supplyDate.rule.ISSUER_ISSUE_DATE",
                    "{date}: the issue date, as no other supply date is printed (VAT Act § 169 g))",
                ),
            SupplyDateRule.ONE_OFF_PRINTED to
                Template(
                    "supplyDate.rule.ONE_OFF_PRINTED",
                    "{date}: a one-off supply, completed on the day printed (VAT Act § 55 (1), § 56)",
                ),
            SupplyDateRule.ONE_OFF_ISSUE_DATE to
                Template(
                    "supplyDate.rule.ONE_OFF_ISSUE_DATE",
                    "{date}: a one-off supply from an EU supplier, which prints a supply date only when it differs from the issue date " +
                        "(VAT Directive Art. 226 (7); VAT Act § 55 (1))",
                ),
            SupplyDateRule.PERIOD_END to
                Template("supplyDate.rule.PERIOD_END", "{date}: the last day of the period billed, {start} – {end} (VAT Act § 58 (1))"),
            SupplyDateRule.PERIOD_ISSUE_DATE to
                Template(
                    "supplyDate.rule.PERIOD_ISSUE_DATE",
                    "{date}: the issue date, as the invoice was issued and fell due before the period billed ({start} – {end}) ended " +
                        "(VAT Act § 58 (1a) a))",
                ),
            SupplyDateRule.PERIOD_DUE_DATE to
                Template(
                    "supplyDate.rule.PERIOD_DUE_DATE",
                    "{date}: the due date, as payment falls due after the period billed ({start} – {end}) (VAT Act § 58 (1a) b))",
                ),
            SupplyDateRule.PERIOD_DUE_DATE_CAPPED to
                Template(
                    "supplyDate.rule.PERIOD_DUE_DATE_CAPPED",
                    "{date}: the 60th day after the period billed ({start} – {end}), as payment falls due later (VAT Act § 58 (1a) b))",
                ),
            SupplyDateRule.PREPAYMENT to
                Template("supplyDate.rule.PREPAYMENT", "{date}: a prepayment, taxed on the day it was paid (VAT Act § 59 (1), (3))"),
            SupplyDateRule.CUSTOMS_DECISION to
                Template(
                    "supplyDate.rule.CUSTOMS_DECISION",
                    "{date}: import VAT set by a customs decision, deductible once the decision is held and the tax paid " +
                        "(VAT Act § 120 c), § 127 (1) c))",
                ),
            SupplyDateRule.OWNER to Template("supplyDate.rule.OWNER", "{date}: set by hand"),
        )

    private val UNKNOWN_TEXTS =
        mapOf(
            "kind" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.kind",
                    "Invoice {number}: it is not known whether it bills a one-off supply, a period or a prepayment, which decides its " +
                        "supply date (VAT Act §§ 55–59); set what it bills",
                ),
            "period" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.period",
                    "Invoice {number} bills a period, but not which one, and its supply date depends on it (VAT Act § 58); " +
                        "set the period's first and last day",
                ),
            "periodReversed" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.periodReversed",
                    "Invoice {number}: the period billed ends ({end}) before it starts ({start})",
                ),
            "periodTooLong" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.periodTooLong",
                    "Invoice {number} bills more than 12 months ({start} – {end}): such a service is also supplied, pro rata, on " +
                        "each 31 December (VAT Act § 58 (3) a)), which this app does not split",
                ),
            "dueDate" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.dueDate",
                    "Invoice {number} bills the period {start} – {end} without a payment due date. The due date agreed decides its " +
                        "supply date (VAT Act § 58 (1a)), and the day it was paid does not stand in for it; set the due date in the " +
                        "supplier's terms, or the supply date. If this supplier's invoices are always due on their issue date (charged " +
                        "when issued), say so once for the supplier, on its Decisions tab",
                ),
            "paidDate" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.paidDate",
                    "Invoice {number} is a prepayment without the date it was paid, which is its supply date (VAT Act § 59 (1)); " +
                        "set the payment date",
                ),
            "supplyDate" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.supplyDate",
                    "Invoice {number} from a supplier outside the EU bills a one-off supply without a supply date (VAT Act § 55 (1)); " +
                        "set the day the supply was completed",
                ),
            "importVatPaid" to
                Template(
                    "issue.SUPPLY_DATE_UNKNOWN.importVatPaid",
                    "Customs decision {number}: its import VAT is deducted once paid (VAT Act § 127 (1) c)); set the day you paid it",
                ),
        )
}
