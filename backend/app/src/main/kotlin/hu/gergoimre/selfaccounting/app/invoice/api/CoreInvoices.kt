package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.partner.api.DueOnIssueSuppliers
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.classify.BillingPeriod
import hu.gergoimre.selfaccounting.core.classify.ClassifiedInvoice
import hu.gergoimre.selfaccounting.core.classify.ClassifiedItem
import hu.gergoimre.selfaccounting.core.classify.InvoiceClassifier
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.InvoiceItemFacts
import hu.gergoimre.selfaccounting.core.classify.OwnIdentity
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.SupplyDate
import hu.gergoimre.selfaccounting.core.classify.SupplyDates
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.classify.SupplyTerms
import hu.gergoimre.selfaccounting.core.classify.VatLineBuild
import hu.gergoimre.selfaccounting.core.classify.VatLines
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection as CoreDirection

/** [facts] is null when the stored invoice lacks something core needs; [issues] then say what. */
data class FactsResult(
    val facts: InvoiceFacts?,
    val issues: List<Issue>,
)

/**
 * Stored invoices (from NAV or read from a PDF) as core [InvoiceFacts], and their classification by
 * core's [InvoiceClassifier] with the owner's supplier decisions. Nothing is filled in by default:
 * a missing date, amount or tax point is a blocking issue, not a zero.
 */
@Component
class CoreInvoices(
    private val owner: OwnerNumbers,
    private val ruleBook: RuleBook,
    private val dueOnIssueSuppliers: DueOnIssueSuppliers,
) {
    /** Built per use: the owner's tax number can be entered in Settings while the app runs. */
    private fun classifier() = InvoiceClassifier(OwnIdentity(owner.taxNumber().orEmpty(), owner.euVatNumber), ruleBook)

    /**
     * The invoice as core's facts, its tax point set by core's supply-date rule ([SupplyDates]); a
     * supply date the rule cannot determine leaves no facts and blocks with the rule's issue.
     */
    fun facts(invoice: Invoice): FactsResult {
        val issues = invoice.sourceIssues.toMutableList()
        val header =
            when (val read = header(invoice)) {
                is Read.Blocked -> return FactsResult(null, issues + read.issue)
                is Read.Ok -> read.value
            }
        val lines = invoice.lines.map { item(invoice, it, header.currency) }
        issues += lines.mapNotNull { (it as? Read.Blocked)?.issue }
        val items = lines.mapNotNull { (it as? Read.Ok)?.value }
        if (owner.taxNumber() == null) {
            issues += issue("OWN_TAX_NUMBER_NOT_SET", blocking = true)
        }
        val printed = invoiceFacts(invoice, header, items)
        return when (val supply = SupplyDates.determine(supplyTerms(invoice, printed, header))) {
            is SupplyDate.Determined -> FactsResult(supply.applyTo(printed), issues)
            is SupplyDate.Undetermined -> FactsResult(null, issues + supply.issue.forInvoice(invoice.id))
        }
    }

    /** The invoice's supply date and the rule that gave it, for the owner; null while its dates or currency are missing. */
    fun supplyDate(invoice: Invoice): SupplyDate? {
        val header = (header(invoice) as? Read.Ok)?.value ?: return null
        return SupplyDates.determine(supplyTerms(invoice, invoiceFacts(invoice, header, emptyList()), header))
    }

    /**
     * What [invoice] says about its supply; the owner's date is the one set on its lines (only the
     * owner sets one), and the owner's word that its partner's invoices fall due on issue comes from
     * the partner's decisions.
     */
    private fun supplyTerms(
        invoice: Invoice,
        printed: InvoiceFacts,
        header: Header,
    ): SupplyTerms {
        val start = invoice.billingPeriodStart
        val end = invoice.billingPeriodEnd
        // Core lets the decision fill only a periodic invoice's missing due date, so other invoices never look it up.
        val couldBillAPeriod = invoice.billingKind == BillingKind.PERIODIC || (invoice.billingKind == null && start != null && end != null)
        val dueOnIssue =
            couldBillAPeriod &&
                invoice.paymentDueDate == null &&
                header.ownerDate == null &&
                invoice.partnerLink?.partnerId?.let(dueOnIssueSuppliers::dueOnIssue) == true
        return SupplyTerms(
            number = printed.number,
            direction = printed.direction,
            partnerCountry = printed.resolvedPartnerCountry,
            issueDate = header.issueDate,
            printedSupplyDate = invoice.deliveryDate,
            paymentDueDate = invoice.paymentDueDate,
            billingKind = invoice.billingKind,
            billingPeriod = if (start != null && end != null) BillingPeriod(start, end) else null,
            paidDate = invoice.paidDate,
            ownerDate = header.ownerDate,
            dueOnIssue = dueOnIssue,
            linePeriods = invoice.linePeriods.map(::linePeriod),
            customsDecision = invoice.lines.isNotEmpty() && invoice.lines.all { it.vatTreatment == VatTreatment.IMPORT_VAT },
        )
    }

    /** The period a line bills, or null when it prints no whole period. */
    private fun linePeriod(line: InvoiceLinePeriod): BillingPeriod? {
        val start = line.periodStart
        val end = line.periodEnd
        return if (start != null && end != null) BillingPeriod(start, end) else null
    }

    /** What core needs of a stored invoice, or the blocking issue that says what is missing. */
    private sealed interface Read<out T> {
        data class Ok<T>(
            val value: T,
        ) : Read<T>

        data class Blocked(
            val issue: Issue,
        ) : Read<Nothing>
    }

    /** The dates and currency every line of an invoice shares; [ownerDate] is the supply date the owner set on the lines. */
    private data class Header(
        val issueDate: LocalDate,
        val ownerDate: LocalDate?,
        val currency: CurrencyCode,
    )

    private fun header(invoice: Invoice): Read<Header> {
        val ref = invoiceRef(invoice)
        val issueDate =
            invoice.issueDate
                ?: return Read.Blocked(issue("INVOICE_DATE_MISSING", blocking = true, ref + ("partner" to (partnerName(invoice) ?: "–"))))
        val linePoints = invoice.lines.mapNotNull { it.taxPoint }.distinct()
        if (linePoints.size > 1) {
            return Read.Blocked(
                issue("INVOICE_TAX_POINTS_DIFFER", blocking = true, ref + ("dates" to linePoints.sorted().joinToString())),
            )
        }
        val currency = invoice.currency?.let(CurrencyCode::ofOrNull) ?: return Read.Blocked(currencyIssue(invoice))
        return Read.Ok(Header(issueDate, linePoints.singleOrNull(), currency))
    }

    private fun item(
        invoice: Invoice,
        line: InvoiceLine,
        currency: CurrencyCode,
    ): Read<InvoiceItemFacts> {
        val ref = invoiceRef(invoice) + ("line" to line.lineNo)
        val net = line.netAmount ?: return Read.Blocked(issue("LINE_NET_MISSING", blocking = true, ref))
        val vat =
            line.vatAmount ?: if (line.vatRate == null || line.vatRate.signum() == 0) {
                BigDecimal.ZERO
            } else {
                return Read.Blocked(issue("LINE_VAT_MISSING", blocking = true, ref + ("rate" to line.vatRate)))
            }
        return Read.Ok(
            InvoiceItemFacts(
                id = "${line.lineNo}",
                netAmount = Money(net, currency),
                vatAmount = Money(vat, currency),
                vatPercentage = line.vatRate,
                vatExemptionCase = line.vatExemptionCase,
                vatOutOfScopeCase = line.vatOutOfScopeCase,
                domesticReverseCharge = line.domesticReverseCharge,
                supplyKind = line.supplyKind ?: supplyKind(invoice.goodsOrServices),
                advance = line.advance,
                netAmountHuf = line.netHuf?.takeIf { line.hufPrinted },
                vatAmountHuf = line.vatHuf?.takeIf { line.hufPrinted },
                description = line.description,
            ),
        )
    }

    private fun supplyKind(goodsOrServices: GoodsOrServices?): SupplyKind =
        when (goodsOrServices) {
            GoodsOrServices.SERVICES -> SupplyKind.SERVICE
            GoodsOrServices.GOODS -> SupplyKind.GOODS
            GoodsOrServices.MIXED, null -> SupplyKind.UNKNOWN
        }

    private fun invoiceFacts(
        invoice: Invoice,
        header: Header,
        items: List<InvoiceItemFacts>,
    ): InvoiceFacts {
        val inbound = invoice.direction == InvoiceDirection.INBOUND
        val partnerName = partnerName(invoice)
        val partnerCountry = (if (inbound) invoice.supplierCountry else invoice.customerCountry)?.uppercase()
        return InvoiceFacts(
            id = "invoice:${invoice.id}",
            number = invoice.invoiceNumber ?: "–",
            direction = if (inbound) CoreDirection.INBOUND else CoreDirection.OUTBOUND,
            // Also core's supplier-memory key, so a nameless partner stays unique to its invoice.
            partnerName = partnerName ?: "#${invoice.id}",
            partnerId = invoice.partnerLink?.partnerId?.toString(),
            partnerCountry = partnerCountry,
            partnerHuTaxNumber = if (inbound) invoice.supplierTaxNumber else invoice.customerTaxNumber,
            partnerCommunityVatNumber = if (inbound) invoice.supplierEuVatNumber else invoice.customerEuVatNumber,
            customerVatStatus = invoice.customerVatStatus,
            issueDate = header.issueDate,
            // The printed date until core's supply-date rule sets the supply date (facts).
            taxPointDate = invoice.deliveryDate ?: header.issueDate,
            paymentDueDate = invoice.paymentDueDate,
            currency = header.currency,
            periodicSettlement = invoice.periodicSettlement,
            foreignVatCharged = inbound && foreignVatCharged(invoice, partnerCountry, invoice.deliveryDate ?: header.issueDate),
            ownTaxNumbersOnInvoice =
                listOfNotNull(
                    if (inbound) invoice.customerTaxNumber else invoice.supplierTaxNumber,
                    if (inbound) invoice.customerEuVatNumber else invoice.supplierEuVatNumber,
                ).filter { it.isNotBlank() }.toSet(),
            items = items,
        )
    }

    private fun partnerName(invoice: Invoice): String? =
        (if (invoice.direction == InvoiceDirection.INBOUND) invoice.supplierName else invoice.customerName)?.takeIf { it.isNotBlank() }

    private fun invoiceRef(invoice: Invoice): List<Pair<String, Any?>> =
        listOf("invoiceId" to invoice.id, "number" to (invoice.invoiceNumber ?: "–"))

    /** The VAT lines of a classified invoice, at the rates of its tax point year ([VatLines.convert]). */
    fun vatLines(
        classified: ClassifiedInvoice,
        fx: FxConverter,
        memory: SupplierMemory,
    ): VatLineBuild = VatLines.convert(classified, fx, memory, ruleBook)

    /**
     * Core's classification with the owner's supplier decisions. When the owner set every line's
     * treatment on this invoice by hand (CONFIRMED), those treatments replace the rules' result.
     */
    fun classify(
        invoice: Invoice,
        facts: InvoiceFacts,
        memory: SupplierMemory,
    ): ClassifiedInvoice {
        val classified = classifier().classify(facts, memory)
        if (invoice.classificationStatus != ClassificationStatus.CONFIRMED) return classified
        val byLine = invoice.lines.associateBy { "${it.lineNo}" }
        val items =
            classified.items.map { item ->
                val treatment = byLine[item.itemId]?.vatTreatment ?: return@map item
                val issues =
                    if (treatment == VatTreatment.UNSUPPORTED) {
                        listOf(issue("OWNER_MARKED_UNSUPPORTED", blocking = true, "number" to facts.number, "line" to item.itemId))
                    } else {
                        emptyList()
                    }
                ClassifiedItem(
                    item.itemId,
                    treatment,
                    byLine[item.itemId]?.treatmentBasis ?: Catalog.text("classification.manualLine"),
                    false,
                    null,
                    issues,
                )
            }
        return classified.copy(items = items)
    }

    /** Why [invoice] has no currency the engines can use: none printed, or a code the app does not know. */
    private fun currencyIssue(invoice: Invoice): Issue {
        val id = "invoiceId" to invoice.id
        val number = "number" to (invoice.invoiceNumber ?: "–")
        val printed = invoice.currency?.takeIf { it.isNotBlank() }
        return if (printed == null) {
            issue("CURRENCY_MISSING", true, id, number)
        } else {
            issue("CURRENCY_UNKNOWN", true, id, number, "currency" to printed)
        }
    }

    /**
     * A foreign supplier's VAT at a rate Hungary does not have (e.g. Irish 23%) is that country's
     * VAT, never deductible here. A Hungarian rate from a foreign supplier stays undecided (it may
     * be Hungarian VAT through OSS), which the classifier asks about.
     */
    private fun foreignVatCharged(
        invoice: Invoice,
        partnerCountry: String?,
        printedDate: LocalDate,
    ): Boolean {
        // Without that year's rates nothing is foreign for sure; the VAT period of that year blocks anyway (RULES_MISSING).
        if (!ruleBook.has(printedDate.year)) return false
        val rates = ruleBook.forYear(printedDate.year).vatRates.value
        return partnerCountry != null && partnerCountry != "HU" &&
            invoice.lines.any { line ->
                val rate = line.vatRate
                (line.vatAmount ?: BigDecimal.ZERO).signum() > 0 && rate != null && rate.signum() > 0 && !rates.isKnown(rate)
            }
    }
}
