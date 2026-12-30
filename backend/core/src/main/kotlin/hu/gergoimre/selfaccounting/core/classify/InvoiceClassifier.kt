package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.rules.Sourced
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal

/** Hungarian VAT rates the classifier accepts on domestic invoices. */
object HungarianVatRates {
    // TODO(RuleBook): move into TaxYearRules; VatEngine's row mapping (05/06/07, 64/65/66) uses the same three rates.
    val rates: Sourced<List<BigDecimal>> =
        Sourced.confirmed(
            listOf(BigDecimal("0.05"), BigDecimal("0.18"), BigDecimal("0.27")),
            "Áfa tv. 82. § (1)–(2), 3. és 3/A. melléklet",
        )

    /**
     * The general rate, used for reverse-charged services (Áfa tv. 82. § (1)).
     *
     * TODO(RuleBook): move into TaxYearRules.
     */
    val general: Sourced<BigDecimal> = Sourced.confirmed(BigDecimal("0.27"), "Áfa tv. 82. § (1)")

    fun isKnown(rate: BigDecimal): Boolean = rates.value.any { it.compareTo(rate) == 0 }
}

/** The VAT treatment decided for one invoice item, with the rule that decided it. */
data class ClassifiedItem(
    val itemId: String,
    /** UNSUPPORTED whenever the rules could not decide, so the VAT engine blocks the period. */
    val treatment: VatTreatment,
    /** The rule applied and its legal source, shown to the owner. */
    val basis: Text,
    /** The owner must answer a question (stored as a [SupplierDecision]) before this item is final. */
    val needsDecision: Boolean,
    /** What the owner is asked to confirm when [needsDecision]. */
    val suggestion: VatTreatment?,
    val issues: List<Issue>,
)

data class ClassifiedInvoice(
    val facts: InvoiceFacts,
    val items: List<ClassifiedItem>,
    val invoiceIssues: List<Issue>,
) {
    /** Every issue of the invoice and its items; the app adds these to the VAT period the invoice falls in. */
    val issues: List<Issue> get() = invoiceIssues + items.flatMap { it.issues }
    val isBlocked: Boolean get() = issues.any { it.blocking }

    fun item(id: String): ClassifiedItem = items.first { it.itemId == id }
}

/**
 * Decides the [VatTreatment] of each invoice item from [InvoiceFacts] alone, following the treatment
 * table in the research report (2665 kitöltési útmutató rows) and research_notes afa.md. Whatever the
 * rules cannot decide becomes a blocking question, answered once per partner through [SupplierMemory];
 * the memory never overrides a case the rules decide from the invoice itself.
 */
class InvoiceClassifier(
    own: OwnIdentity,
) {
    private val purchases = PurchaseRules(own)

    fun classify(
        invoice: InvoiceFacts,
        memory: SupplierMemory,
    ): ClassifiedInvoice {
        val invoiceIssues = mutableListOf<Issue>()
        if (invoice.items.isEmpty()) {
            invoiceIssues +=
                Template("issue.INVOICE_WITHOUT_ITEMS", "Invoice {invoice} ({partner}) has no items")
                    .issue(blocking = true, "invoice" to invoice.number, "partner" to invoice.partnerName)
        }
        val decision = memory.find(PartnerKeys.forInvoice(invoice))
        decision?.treatmentFor(invoice.direction)?.takeIf { it !in allowedFor(invoice.direction) }?.let {
            val template =
                when (invoice.direction) {
                    InvoiceDirection.INBOUND -> {
                        Template(
                            "issue.SUPPLIER_DECISION_INVALID.inbound",
                            "{decision} says {treatment}, which is not a treatment for an INBOUND invoice",
                        )
                    }

                    InvoiceDirection.OUTBOUND -> {
                        Template(
                            "issue.SUPPLIER_DECISION_INVALID.outbound",
                            "{decision} says {treatment}, which is not a treatment for an OUTBOUND invoice",
                        )
                    }
                }
            invoiceIssues += template.issue(blocking = true, "decision" to decision.describe(), "treatment" to it)
        }
        val usableDecision =
            decision?.takeIf {
                it.treatmentFor(invoice.direction).let { t ->
                    t == null ||
                        t in allowedFor(invoice.direction)
                }
            }
        val items =
            invoice.items.map { item ->
                val context = ItemContext(invoice, item, usableDecision)
                when (invoice.direction) {
                    InvoiceDirection.INBOUND -> purchases.classify(context)
                    InvoiceDirection.OUTBOUND -> SaleRules.classify(context)
                }
            }
        return ClassifiedInvoice(invoice, items, invoiceIssues)
    }

    private fun allowedFor(direction: InvoiceDirection): Set<VatTreatment> =
        when (direction) {
            InvoiceDirection.INBOUND -> {
                setOf(
                    VatTreatment.DOMESTIC_PURCHASE,
                    VatTreatment.EU_SERVICE_PURCHASE,
                    VatTreatment.NON_EU_SERVICE_PURCHASE,
                    VatTreatment.NO_VAT_PURCHASE,
                    VatTreatment.UNSUPPORTED,
                )
            }

            InvoiceDirection.OUTBOUND -> {
                setOf(
                    VatTreatment.DOMESTIC_SALE,
                    VatTreatment.EU_B2B_SERVICE_SALE,
                    VatTreatment.NON_EU_SERVICE_SALE,
                    VatTreatment.UNSUPPORTED,
                )
            }
        }
}
