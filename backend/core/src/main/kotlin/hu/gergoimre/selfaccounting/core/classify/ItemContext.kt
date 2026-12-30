package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.rules.VatRates
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal

/**
 * One invoice item being classified, with the owner's stored [decision] for its partner, and the ways
 * its classification can end: decided by the rules, unsupported, or waiting for the owner.
 */
internal class ItemContext(
    val invoice: InvoiceFacts,
    val item: InvoiceItemFacts,
    val decision: SupplierDecision?,
    /** The Hungarian VAT rates of the invoice's tax point year; null when the rule book has no such year. */
    private val vatRates: VatRates?,
) {
    val country: String? = invoice.resolvedPartnerCountry
    val kind: SupplyKind =
        if (item.supplyKind == SupplyKind.UNKNOWN) decision?.supplyKind ?: SupplyKind.UNKNOWN else item.supplyKind

    /** Params of the "Invoice {invoice} item {item} ({partner})" prefix most messages start with. */
    val label: List<Pair<String, Any>>
        get() = listOf("invoice" to invoice.number, "item" to item.id, "partner" to invoice.partnerName)
    val hasVat: Boolean get() = !item.vatAmount.isZero

    fun decided(
        treatment: VatTreatment,
        basis: Text,
    ) = ClassifiedItem(item.id, treatment, basis, false, null, emptyList())

    /** [template] starts with the "Invoice {invoice} item {item} ({partner})" prefix; [params] fill the rest. */
    fun unsupported(
        template: Template,
        vararg params: Pair<String, Any>,
    ): ClassifiedItem {
        val issue = template.issue(blocking = true, label + params)
        return ClassifiedItem(item.id, VatTreatment.UNSUPPORTED, issue.asText(), false, null, listOf(issue))
    }

    /** A case only the owner can decide: the memory answers it, otherwise it blocks as UNSUPPORTED with a suggestion. */
    fun undecided(
        template: Template,
        suggestion: VatTreatment?,
        vararg params: Pair<String, Any>,
    ): ClassifiedItem {
        ownerAnswer()?.let { return it }
        val issue = template.issue(blocking = true, label + params)
        return ClassifiedItem(item.id, VatTreatment.UNSUPPORTED, issue.asText(), true, suggestion, listOf(issue))
    }

    /** The item as the owner's stored decision classifies it; null when the decision names no treatment. */
    fun ownerAnswer(): ClassifiedItem? {
        val answer = decision ?: return null
        val treatment = answer.treatmentFor(invoice.direction) ?: return null
        val issues =
            if (treatment in setOf(VatTreatment.EU_SERVICE_PURCHASE, VatTreatment.EU_B2B_SERVICE_SALE, VatTreatment.EU_GOODS_PURCHASE)) {
                listOfNotNull(
                    missingPartnerVatNumber(
                        Template(
                            "issue.PARTNER_EU_VAT_NUMBER_MISSING.decision",
                            "Invoice {invoice} item {item} ({partner}): the partner's EU VAT number is missing; the A60 needs it",
                        ),
                    ),
                )
            } else {
                emptyList()
            }
        return ClassifiedItem(item.id, treatment, answer.describe(), false, null, issues)
    }

    /**
     * Null when [rate] is a Hungarian VAT rate of the invoice's year; otherwise the item, blocked because
     * the rate is not one of that year's, or because the rule book has no rates for that year.
     */
    fun unknownRate(rate: BigDecimal): ClassifiedItem? =
        when {
            vatRates == null -> unsupported(RULES_MISSING_VAT_RATES, "year" to invoice.taxPointDate.year)
            vatRates.isKnown(rate) -> null
            else -> unsupported(VAT_RATE_UNSUPPORTED, "rate" to rate)
        }

    /** [template] says why the number is needed; it is an `issue.PARTNER_EU_VAT_NUMBER_MISSING.*` wording. */
    fun missingPartnerVatNumber(template: Template): Issue? =
        if (invoice.partnerCommunityVatNumber.isNullOrBlank()) template.issue(blocking = true, label) else null

    /**
     * VAT on a line should be net × rate; a larger gap than rounding is a data or invoice error worth
     * showing. On a purchase it blocks until settled (the owner's decision, 2026-12-29): the VAT is
     * deducted as stored, so a wrong figure goes straight into the return.
     */
    fun vatAmountCheck(): Issue? {
        val rate = item.vatPercentage ?: return null
        val expected = item.netAmount * rate
        val tolerance = if (invoice.currency == Forint.HUF) BigDecimal.ONE else BigDecimal("0.02")
        return if ((item.vatAmount - expected).abs().amount > tolerance) {
            Template(
                "issue.VAT_AMOUNT_MISMATCH",
                "Invoice {invoice} item {item} ({partner}): VAT {vat#money:currency} differs from " +
                    "net {net#money:currency} × {rate} = {expected#money:currency}",
            ).issue(
                blocking = invoice.direction == InvoiceDirection.INBOUND,
                label +
                    listOf(
                        "vat" to item.vatAmount,
                        "net" to item.netAmount,
                        "rate" to rate,
                        "expected" to expected,
                        "currency" to invoice.currency,
                    ),
            )
        } else {
            null
        }
    }

    companion object {
        val DOMESTIC_REVERSE_CHARGE =
            Template(
                "issue.DOMESTIC_REVERSE_CHARGE",
                "Invoice {invoice} item {item} ({partner}) is domestic reverse charge (VAT Act § 142), which this app does not file",
            )
        val RULES_MISSING_VAT_RATES =
            Template(
                "issue.RULES_MISSING.vatRates",
                "Invoice {invoice} item {item} ({partner}): there is no rule book for {year}, so its VAT rate cannot be checked",
            )
        val VAT_RATE_UNSUPPORTED =
            Template("issue.VAT_RATE_UNSUPPORTED", "Invoice {invoice} item {item} ({partner}) has VAT rate {rate}")
    }
}
