package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.ItemForints
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal
import java.time.LocalDate

data class VatLineBuild(
    val lines: List<VatLine>,
    val issues: List<Issue>,
)

/** Turns classified invoice items into [VatLine]s for the VAT engine. */
object VatLines {
    private val SELF_ASSESSED = setOf(VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.NON_EU_SERVICE_PURCHASE)
    private val EU_TREATMENTS = setOf(VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.EU_B2B_SERVICE_SALE, VatTreatment.EU_GOODS_PURCHASE)
    private val DOMESTIC = setOf(VatTreatment.DOMESTIC_SALE, VatTreatment.DOMESTIC_PURCHASE)

    /** Lines whose VAT is the one printed on their document: the invoice's, or the customs decision's. */
    private val PRINTED_VAT = DOMESTIC + VatTreatment.IMPORT_VAT

    /**
     * The day the tax on an intra-Community acquisition of goods is determined (Áfa tv. 63. § (1)): when
     * the invoice certifying the supply is issued, but no later than the 15th day of the month after the
     * supply. It is also the day of its exchange rate (80. § (1) a)).
     */
    fun goodsAcquisitionTaxPoint(invoice: InvoiceFacts): LocalDate = goodsAcquisitionTaxPoint(invoice.issueDate, invoice.taxPointDate)

    /** [goodsAcquisitionTaxPoint] of goods supplied on [supplied] and invoiced on [issued]. */
    fun goodsAcquisitionTaxPoint(
        issued: LocalDate,
        supplied: LocalDate,
    ): LocalDate = minOf(issued, supplied.plusMonths(1).withDayOfMonth(ACQUISITION_DAY_OF_NEXT_MONTH))

    private const val ACQUISITION_DAY_OF_NEXT_MONTH = 15

    /**
     * One line from forint amounts the caller already converted. Reverse-charged services get the
     * general 27% rate: the classifier only accepts general-rule services, and the few reduced-rate
     * services do not occur in this profile (assumption, shown in the line note).
     */
    fun build(
        invoice: ClassifiedInvoice,
        item: ClassifiedItem,
        netHuf: Money,
        vatHuf: Money,
        /** Has the tax point year: [convert] blocks a self-assessed line of a year it lacks. */
        ruleBook: RuleBook,
        deductibleShare: BigDecimal = BigDecimal.ONE,
    ): VatLine {
        val facts = invoice.facts
        val itemFacts = facts.items.first { it.id == item.itemId }
        val rate = lineRate(item.treatment, facts, itemFacts, ruleBook)
        return VatLine(
            id = "${facts.id}/${item.itemId}",
            taxPoint = if (item.treatment == VatTreatment.EU_GOODS_PURCHASE) goodsAcquisitionTaxPoint(facts) else facts.taxPointDate,
            treatment = item.treatment,
            netHuf = netHuf,
            rate = rate,
            vatHuf =
                if (item.treatment in PRINTED_VAT) {
                    vatHuf
                } else {
                    Forint.ZERO
                },
            counterpartyEuVatNumber =
                facts.partnerCommunityVatNumber
                    ?.takeIf {
                        item.treatment in EU_TREATMENTS
                    }?.let(EuMemberStates::normaliseVatNumber),
            deductibleShare = deductibleShare,
            note =
                if (item.treatment in SELF_ASSESSED) {
                    Template(
                        "vatLine.note.selfAssessed",
                        "{partner} {invoice}: {basis} (self-assessed at the general rate, VAT Act § 82 (1))",
                    ).text(
                        "partner" to facts.partnerName,
                        "invoice" to facts.number,
                        "basis" to item.basis,
                    )
                } else {
                    Template("vatLine.note", "{partner} {invoice}: {basis}").text(
                        "partner" to facts.partnerName,
                        "invoice" to facts.number,
                        "basis" to item.basis,
                    )
                },
        )
    }

    /** Why [item] cannot become a line (a domestic line without its rate, a self-assessed one without its year's rates), or null. */
    private fun unbuildable(
        invoice: ClassifiedInvoice,
        item: ClassifiedItem,
        itemFacts: InvoiceItemFacts,
        ruleBook: RuleBook,
    ): Issue? {
        val label = listOf("invoice" to invoice.facts.number, "item" to item.itemId, "partner" to invoice.facts.partnerName)
        val year = invoice.facts.taxPointDate.year
        return when {
            item.treatment in DOMESTIC && itemFacts.vatPercentage == null -> {
                Template(
                    "issue.VAT_RATE_MISSING.domestic",
                    "Invoice {invoice} item {item} ({partner}) is domestic, but has no VAT rate: complete the invoice data",
                ).issue(blocking = true, label)
            }

            item.treatment in SELF_ASSESSED && !ruleBook.has(year) -> {
                ItemContext.RULES_MISSING_VAT_RATES.issue(blocking = true, label + ("year" to year))
            }

            item.treatment == VatTreatment.EU_GOODS_PURCHASE -> {
                goodsRateProblem(invoice, itemFacts, ruleBook, label)
            }

            else -> {
                null
            }
        }
    }

    private fun lineRate(
        treatment: VatTreatment,
        facts: InvoiceFacts,
        itemFacts: InvoiceItemFacts,
        ruleBook: RuleBook,
    ): BigDecimal =
        when (treatment) {
            VatTreatment.DOMESTIC_SALE, VatTreatment.DOMESTIC_PURCHASE -> {
                checkNotNull(itemFacts.vatPercentage) { "a domestic line needs its rate" }
            }

            in SELF_ASSESSED -> {
                ruleBook
                    .forYear(facts.taxPointDate.year)
                    .vatRates.value.general
            }

            VatTreatment.EU_GOODS_PURCHASE -> {
                checkNotNull(itemFacts.vatPercentage) { "an acquisition needs the Hungarian rate of its goods" }
            }

            VatTreatment.IMPORT_VAT -> {
                itemFacts.vatPercentage ?: BigDecimal.ZERO
            }

            else -> {
                BigDecimal.ZERO
            }
        }

    /**
     * An acquisition is taxed at the rate its goods have in Hungary (Áfa tv. 82. §, 3. melléklet), which
     * the supplier's invoice does not show: the owner gives it on the line, and nothing is assumed.
     */
    private fun goodsRateProblem(
        invoice: ClassifiedInvoice,
        itemFacts: InvoiceItemFacts,
        ruleBook: RuleBook,
        label: List<Pair<String, Any>>,
    ): Issue? {
        val rate =
            itemFacts.vatPercentage ?: return Template(
                "issue.VAT_RATE_MISSING.acquisition",
                "Invoice {invoice} item {item} ({partner}) is goods from another member state: set the Hungarian VAT rate " +
                    "of these goods on the line (VAT Act § 82, Annex 3) so the acquisition can be self-assessed",
            ).issue(blocking = true, label)
        val year = goodsAcquisitionTaxPoint(invoice.facts).year
        return when {
            !ruleBook.has(year) -> {
                ItemContext.RULES_MISSING_VAT_RATES.issue(blocking = true, label + ("year" to year))
            }

            !ruleBook
                .forYear(year)
                .vatRates.value
                .isKnown(rate) -> {
                ItemContext.VAT_RATE_UNSUPPORTED.issue(
                    blocking = true,
                    label + ("rate" to rate),
                )
            }

            else -> {
                null
            }
        }
    }

    /**
     * Converts and builds every line of [invoice]. Forint amounts printed on the invoice (Áfa tv. 172. §)
     * are used for domestic lines, because deductible VAT cannot exceed the VAT on the invoice
     * (127. § (4)); a different result from our own conversion is reported. Lines of foreign
     * suppliers are converted with the taxpayer's 80. § rate. A domestic line without a VAT rate (the
     * owner's answer made it domestic) blocks: its VAT cannot go in any rate's row, and so does a
     * self-assessed line in a year without a rule book: its rate would be a guess.
     */
    fun convert(
        invoice: ClassifiedInvoice,
        fx: FxConverter,
        memory: SupplierMemory,
        ruleBook: RuleBook,
    ): VatLineBuild {
        val issues = mutableListOf<Issue>()
        val share = memory.find(PartnerKeys.forInvoice(invoice.facts))?.deductibleShare ?: BigDecimal.ONE
        val lines =
            invoice.items.mapNotNull { item ->
                val itemFacts = invoice.facts.items.first { it.id == item.itemId }
                unbuildable(invoice, item, itemFacts, ruleBook)?.let {
                    issues += it
                    return@mapNotNull null
                }
                when (
                    val forints =
                        fx.vatForints(
                            invoice.facts,
                            itemFacts,
                            goodsAcquisition =
                                item.treatment == VatTreatment.EU_GOODS_PURCHASE,
                        )
                ) {
                    is ItemForints.Missing -> {
                        issues +=
                            Template("issue.FX_FOR_INVOICE_ITEM", "Invoice {invoice} item {item}: {problem}").issue(
                                blocking = forints.issue.blocking,
                                "invoice" to invoice.facts.number,
                                "item" to item.itemId,
                                "problem" to forints.issue.asText(),
                                code = forints.issue.code,
                            )
                        null
                    }

                    is ItemForints.Converted -> {
                        val ownNet = forints.ownNet
                        val printedNet = itemFacts.netAmountHuf
                        if (printedNet != null && (printedNet - ownNet).abs().amount >= BigDecimal.ONE) {
                            issues +=
                                Template(
                                    "issue.INVOICE_FX_DIFFERS",
                                    "Invoice {invoice} item {item}: printed net {printedNet#huf}, ours {ownNet#huf} " +
                                        "at {rate} ({rateDate}): check the rate source and date (report check 8)",
                                ).issue(
                                    blocking = false,
                                    "invoice" to invoice.facts.number,
                                    "item" to item.itemId,
                                    "printedNet" to printedNet,
                                    "ownNet" to ownNet.toWholeForint(),
                                    "rate" to forints.rate.perUnit,
                                    "rateDate" to forints.rate.date,
                                )
                        }
                        build(invoice, item, forints.net, forints.vat, ruleBook, share)
                    }
                }
            }
        return VatLineBuild(lines, issues)
    }
}
