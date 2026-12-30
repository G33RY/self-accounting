package hu.gergoimre.selfaccounting.core.partner

import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.PartnerKeys
import hu.gergoimre.selfaccounting.core.classify.SupplierDecision
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.time.LocalDate

/** The owner's decision fields about a partner, one stored row each. */
enum class DecisionField {
    VAT_TREATMENT_INBOUND,
    VAT_TREATMENT_OUTBOUND,
    SUPPLY_KIND,
    DEDUCTIBLE_SHARE,
    BANK_CATEGORY,
    REVENUE_IN_FULL,

    /** The supplier's invoices fall due on their issue date, in the owner's words (core SupplyTerms.dueOnIssue); only `true`. */
    DUE_ON_ISSUE,
}

/** One decided field: its stored text (an enum name, a decimal, `true`/`false`), who decided it and when. */
data class Decided(
    val value: String,
    val decidedBy: String,
    val decidedOn: LocalDate,
    val note: String? = null,
)

/** A live partner as the classifiers need it: its identifiers and the owner's decisions. */
data class KnownPartner(
    val id: String,
    val displayName: String,
    val identifiers: List<PartnerIdentifier>,
    val decisions: Map<DecisionField, Decided>,
)

/**
 * The partners' decisions as the classifiers' [SupplierMemory] (design §5): each partner's decision
 * under its id, its strong identifiers and its names, so an invoice or bank row not linked yet still
 * finds it. A name two partners share is left out (it decides nothing), and every unshared name of a
 * partner is one name for payment matching.
 */
object PartnerProjection {
    fun memory(partners: List<KnownPartner>): SupplierMemory {
        val nameHolders =
            partners
                .flatMap { p -> p.identifiers.filter { it.kind == IdentifierKind.NAME }.map { it.normalised to p.id } }
                .distinct()
                .groupBy({ it.first }, { it.second })
        val unshared = nameHolders.filterValues { it.size == 1 }.mapValues { it.value.single() }
        val decisions =
            partners.filter { it.decisions.isNotEmpty() }.flatMap { partner ->
                keys(partner, unshared).map { key -> decision(partner, key) }
            }
        val aliases = unshared.mapValues { (_, partnerId) -> PartnerKeys.partner(partnerId) }
        return SupplierMemory(decisions, aliases)
    }

    private fun keys(
        partner: KnownPartner,
        unsharedNames: Map<String, String>,
    ): List<String> =
        listOf(PartnerKeys.partner(partner.id)) +
            partner.identifiers.flatMap { id ->
                when (id.kind) {
                    IdentifierKind.HU_TAX -> {
                        listOf(PartnerKeys.huTaxNumber(id.normalised), PartnerKeys.communityVatNumber("HU${id.normalised}"))
                    }

                    IdentifierKind.EU_VAT -> {
                        listOf(PartnerKeys.communityVatNumber(id.normalised))
                    }

                    IdentifierKind.NAME -> {
                        if (unsharedNames[id.normalised] ==
                            partner.id
                        ) {
                            listOf(PartnerKeys.NAME_PREFIX + id.normalised)
                        } else {
                            emptyList()
                        }
                    }

                    // No printed key has these shapes: a linked invoice finds the decision by its partner.
                    IdentifierKind.FOREIGN_TAX, IdentifierKind.HU_VAT_GROUP -> {
                        emptyList()
                    }
                }
            }

    private fun decision(
        partner: KnownPartner,
        key: String,
    ): SupplierDecision {
        val d = partner.decisions
        val latest = d.values.maxBy { it.decidedOn }
        return SupplierDecision(
            key = key,
            inboundTreatment = d[DecisionField.VAT_TREATMENT_INBOUND]?.value?.let(VatTreatment::valueOf),
            outboundTreatment = d[DecisionField.VAT_TREATMENT_OUTBOUND]?.value?.let(VatTreatment::valueOf),
            supplyKind = d[DecisionField.SUPPLY_KIND]?.value?.let(SupplyKind::valueOf),
            bankCategory = d[DecisionField.BANK_CATEGORY]?.value?.let(BankCategory::valueOf),
            deductibleShare = d[DecisionField.DEDUCTIBLE_SHARE]?.value?.toBigDecimal(),
            revenueInFull = d[DecisionField.REVENUE_IN_FULL]?.value == "true",
            decidedBy = latest.decidedBy,
            decidedOn = latest.decidedOn,
            note = d.values.mapNotNull { it.note }.firstOrNull(),
            partnerName = partner.displayName,
        )
    }
}
