package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.ItemForints
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.toWholeForint
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal

data class VatLineBuild(
    val lines: List<VatLine>,
    val issues: List<Issue>,
)

/** Turns classified invoice items into [VatLine]s for the VAT engine. */
object VatLines {
    private val SELF_ASSESSED = setOf(VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.NON_EU_SERVICE_PURCHASE)
    private val EU_TREATMENTS = setOf(VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.EU_B2B_SERVICE_SALE)
    private val DOMESTIC = setOf(VatTreatment.DOMESTIC_SALE, VatTreatment.DOMESTIC_PURCHASE)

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
        deductibleShare: BigDecimal = BigDecimal.ONE,
    ): VatLine {
        val facts = invoice.facts
        val itemFacts = facts.items.first { it.id == item.itemId }
        val rate =
            when (item.treatment) {
                VatTreatment.DOMESTIC_SALE, VatTreatment.DOMESTIC_PURCHASE -> {
                    checkNotNull(
                        itemFacts.vatPercentage,
                    ) { "a domestic line needs its rate" }
                }

                in SELF_ASSESSED -> {
                    HungarianVatRates.general.value
                }

                else -> {
                    BigDecimal.ZERO
                }
            }
        return VatLine(
            id = "${facts.id}/${item.itemId}",
            taxPoint = facts.taxPointDate,
            treatment = item.treatment,
            netHuf = netHuf,
            rate = rate,
            vatHuf =
                if (item.treatment in DOMESTIC) {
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

    /**
     * Converts and builds every line of [invoice]. Forint amounts printed on the invoice (Áfa tv. 172. §)
     * are used for domestic lines, because deductible VAT cannot exceed the VAT on the invoice
     * (127. § (4)); a different result from our own conversion is reported. Lines of foreign
     * suppliers are converted with the taxpayer's 80. § rate. A domestic line without a VAT rate (the
     * owner's answer made it domestic) blocks: its VAT cannot go in any rate's row.
     */
    fun convert(
        invoice: ClassifiedInvoice,
        fx: FxConverter,
        memory: SupplierMemory,
    ): VatLineBuild {
        val issues = mutableListOf<Issue>()
        val share = memory.find(PartnerKeys.forInvoice(invoice.facts))?.deductibleShare ?: BigDecimal.ONE
        val lines =
            invoice.items.mapNotNull { item ->
                val itemFacts = invoice.facts.items.first { it.id == item.itemId }
                if (item.treatment in DOMESTIC && itemFacts.vatPercentage == null) {
                    issues +=
                        Template(
                            "issue.VAT_RATE_MISSING.domestic",
                            "Invoice {invoice} item {item} ({partner}) is domestic, but has no VAT rate: complete the invoice data",
                        ).issue(
                            blocking = true,
                            "invoice" to invoice.facts.number,
                            "item" to item.itemId,
                            "partner" to invoice.facts.partnerName,
                        )
                    return@mapNotNull null
                }
                when (val forints = fx.vatForints(invoice.facts, itemFacts)) {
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
                        build(invoice, item, forints.net, forints.vat, share)
                    }
                }
            }
        return VatLineBuild(lines, issues)
    }
}
