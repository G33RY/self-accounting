package hu.gergoimre.selfaccounting.core.matching

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import hu.gergoimre.selfaccounting.core.classify.ClassifiedInvoice
import hu.gergoimre.selfaccounting.core.classify.InvoiceItemFacts
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.FxRateDifference
import hu.gergoimre.selfaccounting.core.fx.RateLookup
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate

/**
 * Which rate converts foreign-currency revenue from a sale with no Hungarian VAT base (EU B2B and
 * non-EU services). Szja tv. 6. § (2a) a) points to the VAT-conversion rate only "where the VAT base
 * is in foreign currency"; for these sales that is an open legal question (szja_atalanyado.md §10,
 * report "Nyitott kérdések" 5), so the owner records the answer and until then it blocks.
 */
enum class OutOfScopeRevenueRate {
    /** Same rate as the 91/92 rows (practice sources: Adózóna, onadozo.hu). */
    VAT_CONVERSION_RATE,

    /** General rule: MNB rate on the credit date (Szja tv. 5. § (7), 6. § (1) a)). */
    CREDIT_DATE_MNB_RATE,
    UNDECIDED,
}

/** The owner's explanation for a revenue credit that has no invoice (e.g. an advance before the invoice). */
data class OwnerExplanation(
    /** [BankTransaction.dedupeKey] of the credit. */
    val transactionKey: String,
    val netAmountHuf: Money,
    val note: String,
)

data class RevenueRecognition(
    val items: List<RevenueItem>,
    /** Tax-point vs credit-date rate for every foreign-currency item, for information (report: "mindkét árfolyamváltozatot"). */
    val fxDifferences: List<FxRateDifference>,
    val issues: List<Issue>,
) {
    val isBlocked: Boolean get() = issues.any { it.blocking }
}

/**
 * Turns customer payments into átalány [RevenueItem]s: recognised on the credit date (Szja tv. 9. §
 * (2) a), 10. melléklet I.1 "befolyt"), net of Hungarian VAT (4. melléklet 1.), each payment split
 * over the invoice items in proportion to item net / invoice gross, so partial payments count pro
 * rata. Foreign currency is converted per Szja tv. 6. § (2a) a) with the item's VAT-conversion rate.
 * Cash received for an invoice is received too: it counts exactly as a credit, on the cash date.
 */
class RevenueRecognizer(
    private val fx: FxConverter,
    private val outOfScopeRate: OutOfScopeRevenueRate,
) {
    fun recognise(
        profile: TaxpayerProfile,
        classifications: List<BankClassification>,
        matches: List<PaymentMatch>,
        invoices: List<ClassifiedInvoice>,
        explanations: List<OwnerExplanation> = emptyList(),
        cash: List<CashAllocation> = emptyList(),
    ): RevenueRecognition {
        val issues = mutableListOf<Issue>()
        val differences = mutableListOf<FxRateDifference>()
        val byInvoice = invoices.associateBy { it.facts.id }
        val categoryByKey = classifications.associate { it.transaction.dedupeKey to it.category }
        val explanationByKey = explanations.associateBy { it.transactionKey }
        val credits = matches.filter { it.transaction.amount.isPositive }
        val matchedKeys = credits.map { it.transaction.dedupeKey }.toSet()

        val matched =
            credits.flatMap { match ->
                matchedRevenue(profile, match, categoryByKey[match.transaction.dedupeKey], byInvoice, issues, differences)
            }
        val explained =
            classifications
                .filter { it.category == BankCategory.REVENUE && it.transaction.dedupeKey !in matchedKeys }
                .mapNotNull { revenue ->
                    explainedRevenue(profile, revenue.transaction, explanationByKey[revenue.transaction.dedupeKey], issues)
                }
        val inCash = cash.flatMap { cashRevenue(profile, it, byInvoice, issues, differences) }
        return RevenueRecognition(matched + explained + inCash, differences, issues)
    }

    /** The revenue items of cash received for an outbound invoice. */
    private fun cashRevenue(
        profile: TaxpayerProfile,
        cash: CashAllocation,
        byInvoice: Map<String, ClassifiedInvoice>,
        issues: MutableList<Issue>,
        differences: MutableList<FxRateDifference>,
    ): List<RevenueItem> {
        val payment = cash.payment
        val params = cashParams(cash)
        val invoice = byInvoice[payment.invoiceId]
        if (invoice == null) {
            issues +=
                Template(
                    "issue.INVOICE_NOT_CLASSIFIED.cash",
                    "Cash payment {amount#money:currency} on {date} for {invoice}: the invoice has not been classified",
                ).issue(blocking = true, params)
            return emptyList()
        }
        val ratio =
            costRatio(profile, payment.date, issues, CASH_ACTIVITY_MISSING, CASH_COST_RATIO_AMBIGUOUS, params) ?: return emptyList()
        return allocationRevenue(payment.date, ratio, cash.allocation, invoice, "cash", issues, differences)
    }

    /** Params of the "Cash payment {amount#money:currency} on {date} for {invoice}" prefix. */
    private fun cashParams(cash: CashAllocation): List<Pair<String, Any>> =
        listOf(
            "amount" to cash.payment.amount,
            "currency" to cash.payment.amount.currency,
            "date" to cash.payment.date,
            "invoice" to cash.allocation.invoice.number,
        )

    /** The revenue items of a credit matched to outbound invoices. */
    private fun matchedRevenue(
        profile: TaxpayerProfile,
        match: PaymentMatch,
        category: BankCategory?,
        byInvoice: Map<String, ClassifiedInvoice>,
        issues: MutableList<Issue>,
        differences: MutableList<FxRateDifference>,
    ): List<RevenueItem> {
        val tx = match.transaction
        if (category != null && category != BankCategory.REVENUE && category != BankCategory.UNKNOWN) {
            issues +=
                Template(
                    "issue.MATCHED_CREDIT_NOT_REVENUE",
                    "Credit {amount#money:currency} on {date} '{description}' pays an outbound invoice but is classified {category}: " +
                        "resolve the conflict",
                ).issue(blocking = true, credit(tx) + ("category" to category))
            return emptyList()
        }
        val creditDate = tx.bookedAt.toLocalDate()
        val costRatio =
            costRatio(profile, creditDate, issues, CREDIT_ACTIVITY_MISSING, CREDIT_COST_RATIO_AMBIGUOUS, credit(tx)) ?: return emptyList()
        return match.allocations.flatMap { allocation ->
            val invoice = byInvoice[allocation.invoice.id]
            if (invoice == null) {
                issues +=
                    Template(
                        "issue.INVOICE_NOT_CLASSIFIED",
                        "Credit {amount#money:currency} on {date} '{description}' pays invoice {invoice}, which has not been classified",
                    ).issue(blocking = true, credit(tx) + ("invoice" to allocation.invoice.number))
                emptyList()
            } else {
                allocationRevenue(creditDate, costRatio, allocation, invoice, null, issues, differences)
            }
        }
    }

    /**
     * The part of a payment received on [date] that [allocation] pays on [invoice], split over its
     * items; [kind] marks the references of a payment that is not a credit ("cash").
     */
    private fun allocationRevenue(
        date: LocalDate,
        costRatio: BigDecimal,
        allocation: PaymentAllocation,
        invoice: ClassifiedInvoice,
        kind: String?,
        issues: MutableList<Issue>,
        differences: MutableList<FxRateDifference>,
    ): List<RevenueItem> {
        val gross = invoice.facts.grossTotal
        if (!gross.isPositive) {
            issues +=
                Template(
                    "issue.INVOICE_GROSS_NOT_POSITIVE",
                    "Invoice {invoice} has gross {gross#money:currency}; a payment cannot be split over it",
                ).issue(blocking = true, "invoice" to invoice.facts.number, "gross" to gross, "currency" to invoice.facts.currency)
            return emptyList()
        }
        return invoice.facts.items.mapNotNull { item ->
            // (allocation × item net) ÷ gross at 16 digits, in this order: the golden values pin it.
            val share = (allocation.amount * item.netAmount.amount).div(gross.amount, MathContext.DECIMAL64)
            val reference = "${invoice.facts.number}/${item.id}@$date" + (kind?.let { " $it" } ?: "")
            toHuf(invoice, item, share, date, reference, issues, differences)?.let { netHuf ->
                RevenueItem(date, netHuf, costRatio, reference)
            }
        }
    }

    /** Revenue with no matching invoice, recognised from the owner's explanation; null with a blocking issue without one. */
    private fun explainedRevenue(
        profile: TaxpayerProfile,
        tx: BankTransaction,
        explanation: OwnerExplanation?,
        issues: MutableList<Issue>,
    ): RevenueItem? {
        if (explanation == null) {
            issues +=
                Template(
                    "issue.REVENUE_WITHOUT_INVOICE",
                    "Credit {amount#money:currency} on {date} '{description}' is revenue but no invoice matches it: " +
                        "link the invoice or explain it. " +
                        "A sale needs an invoice (VAT Act § 159), " +
                        "and a fine for not issuing one ends flat-rate taxation (Personal Income Tax Act § 55)",
                ).issue(blocking = true, credit(tx))
            return null
        }
        val creditDate = tx.bookedAt.toLocalDate()
        val costRatio =
            costRatio(profile, creditDate, issues, CREDIT_ACTIVITY_MISSING, CREDIT_COST_RATIO_AMBIGUOUS, credit(tx)) ?: return null
        // A reference, not prose: it is a param of other messages, so it holds only data and the owner's own note.
        val reference = "$creditDate ${tx.amount.amount} ${tx.currency} '${tx.description}': ${explanation.note}"
        return RevenueItem(creditDate, explanation.netAmountHuf, costRatio, reference)
    }

    /** Net revenue in forints for [share] (invoice currency) of one item; null with a blocking issue when no lawful rate is known. */
    private fun toHuf(
        invoice: ClassifiedInvoice,
        item: InvoiceItemFacts,
        share: Money,
        creditDate: LocalDate,
        reference: String,
        issues: MutableList<Issue>,
        differences: MutableList<FxRateDifference>,
    ): Money? {
        val currency = invoice.facts.currency
        if (currency == Forint.HUF) return share

        val treatment = invoice.items.firstOrNull { it.itemId == item.id }?.treatment
        val vatRate = fx.vatRate(invoice.facts, item)
        val creditRate = fx.creditDateRate(currency, creditDate)
        if (vatRate is RateLookup.Found && creditRate is RateLookup.Found) {
            val difference = FxRateDifference(reference, currency, share, vatRate.rate, creditRate.rate)
            differences += difference
            rateDifferenceIssue(difference)?.let(issues::add)
        }
        val chosen = revenueRate(treatment, vatRate, creditRate, reference, issues) ?: return null
        return when (chosen) {
            is RateLookup.Found -> {
                chosen.rate.toHuf(share)
            }

            is RateLookup.Missing -> {
                issues += missingRateIssue(chosen, isTaxPointRate = chosen === vatRate, reference)
                null
            }
        }
    }

    /** A rate difference of at least one forint, shown for information. */
    private fun rateDifferenceIssue(difference: FxRateDifference): Issue? {
        if (difference.difference.abs().amount < BigDecimal.ONE) return null
        return Template(
            "issue.FX_RATE_DIFFERENCE",
            "{reference}: {share#money:currency} is {hufAtTaxPointRate#huf} at the tax-point rate " +
                "and {hufAtCreditDateRate#huf} at the credit-date rate (for information)",
        ).issue(
            blocking = false,
            "reference" to difference.reference,
            "share" to difference.foreignAmount,
            "currency" to difference.currency,
            "hufAtTaxPointRate" to difference.hufAtVatRate.toWholeForint(),
            "hufAtCreditDateRate" to difference.hufAtCreditDateRate.toWholeForint(),
        )
    }

    /** The rate that converts the revenue of an item with [treatment]; null with a blocking issue when no rule says. */
    private fun revenueRate(
        treatment: VatTreatment?,
        vatRate: RateLookup,
        creditRate: RateLookup,
        reference: String,
        issues: MutableList<Issue>,
    ): RateLookup? =
        when (treatment) {
            VatTreatment.DOMESTIC_SALE -> {
                vatRate
            }

            VatTreatment.EU_B2B_SERVICE_SALE, VatTreatment.NON_EU_SERVICE_SALE -> {
                when (outOfScopeRate) {
                    OutOfScopeRevenueRate.VAT_CONVERSION_RATE -> {
                        vatRate
                    }

                    OutOfScopeRevenueRate.CREDIT_DATE_MNB_RATE -> {
                        creditRate
                    }

                    OutOfScopeRevenueRate.UNDECIDED -> {
                        issues +=
                            Template(
                                "issue.REVENUE_FX_RULE_UNDECIDED",
                                "{reference}: foreign-currency revenue without a Hungarian VAT base; " +
                                    "whether Personal Income Tax Act § 6 (2a) (tax-point rate) or the general " +
                                    "§ 6 (1) rule (credit-date MNB rate) applies is an open question: " +
                                    "record the decision agreed with the accountant",
                            ).issue(blocking = true, "reference" to reference)
                        null
                    }
                }
            }

            else -> {
                issues +=
                    Template(
                        "issue.REVENUE_FX_RULE_UNKNOWN",
                        "{reference}: VAT treatment {treatment} does not say which rate converts " +
                            "the revenue (Personal Income Tax Act § 6 (2a))",
                    ).issue(blocking = true, "reference" to reference, "treatment" to treatment.toString())
                null
            }
        }

    private fun missingRateIssue(
        missing: RateLookup.Missing,
        isTaxPointRate: Boolean,
        reference: String,
    ): Issue {
        val template =
            if (isTaxPointRate) {
                Template(
                    "issue.FX_FOR_REVENUE.taxPointRate",
                    "{reference}: {problem} (Personal Income Tax Act § 6 (2a) a): the rate used for the VAT base of the same sale, " +
                        "https://njt.hu/jogszabaly/1995-117-00-00)",
                )
            } else {
                Template(
                    "issue.FX_FOR_REVENUE.creditDateRate",
                    "{reference}: {problem} (Personal Income Tax Act § 5 (7), § 6 (1) a): " +
                        "MNB rate on the day the revenue is obtained (credited, § 9 (2) a)))",
                )
            }
        return template.issue(
            missing.issue.blocking,
            "reference" to reference,
            "problem" to missing.issue.asText(),
            code = missing.issue.code,
        )
    }

    /**
     * The cost ratio of the activity on the day a payment was received; several activities with
     * different ratios cannot be told apart from a payment. [missing] and [ambiguous] word the issue
     * for the payment that [params] describe.
     */
    private fun costRatio(
        profile: TaxpayerProfile,
        date: LocalDate,
        issues: MutableList<Issue>,
        missing: Template,
        ambiguous: Template,
        params: List<Pair<String, Any>>,
    ): BigDecimal? {
        val activities = profile.activitiesOn(date)
        if (activities.isNullOrEmpty()) {
            issues += missing.issue(blocking = true, params)
            return null
        }
        val ratios = activities.map { it.costRatio }.distinctBy { it.stripTrailingZeros() }
        if (ratios.size > 1) {
            issues += ambiguous.issue(blocking = true, params + ("ratios" to ratios))
            return null
        }
        return ratios.single()
    }

    /** Params of the "Credit {amount#money:currency} on {date} '{description}'" prefix. */
    private fun credit(tx: BankTransaction): List<Pair<String, Any>> =
        listOf("amount" to tx.amount, "currency" to tx.currency, "date" to tx.bookedAt.toLocalDate(), "description" to tx.description)

    private companion object {
        val CREDIT_ACTIVITY_MISSING =
            Template(
                "issue.ACTIVITY_MISSING.credit",
                "Credit {amount#money:currency} on {date} '{description}': no registered activity on {date}, so no cost ratio",
            )
        val CREDIT_COST_RATIO_AMBIGUOUS =
            Template(
                "issue.COST_RATIO_AMBIGUOUS",
                "Credit {amount#money:currency} on {date} '{description}': activities with different cost ratios {ratios}; " +
                    "which activity was sold? (Personal Income Tax Act § 53)",
            )
        val CASH_ACTIVITY_MISSING =
            Template(
                "issue.ACTIVITY_MISSING.cash",
                "Cash payment {amount#money:currency} on {date} for {invoice}: no registered activity on {date}, so no cost ratio",
            )
        val CASH_COST_RATIO_AMBIGUOUS =
            Template(
                "issue.COST_RATIO_AMBIGUOUS.cash",
                "Cash payment {amount#money:currency} on {date} for {invoice}: activities with different cost ratios {ratios}; " +
                    "which activity was sold? (Personal Income Tax Act § 53)",
            )
    }
}
