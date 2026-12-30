package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal
import java.time.LocalDate

/**
 * One decision the owner made about a partner, so the same question is asked once per partner, not
 * once per invoice or bank row. Every field is optional: a decision answers only what was asked.
 */
data class SupplierDecision(
    /** A key from [PartnerKeys]. */
    val key: String,
    /**
     * Resolves a purchase (INBOUND invoice) whose VAT treatment the rules could not decide (e.g. own EU
     * VAT number missing). A partner who is both supplier and customer has one treatment per direction.
     */
    val inboundTreatment: VatTreatment? = null,
    /** The same for a sale (OUTBOUND invoice) to this partner. */
    val outboundTreatment: VatTreatment? = null,
    /** Resolves goods vs service when the invoice does not say. */
    val supplyKind: SupplyKind? = null,
    /** Category of bank rows with this counterparty or description. */
    val bankCategory: BankCategory? = null,
    /** Deductible share of input VAT for this supplier's invoices (e.g. 0.7 for a phone, Áfa tv. 124. § (3)). */
    val deductibleShare: BigDecimal? = null,
    /** Name key of the partner this name is another spelling of (e.g. card descriptor "CLAUDE" → "ANTHROPIC IRELAND"). */
    val aliasOf: String? = null,
    /** Every credit of this partner is revenue in its full amount, with no invoice (e.g. card cashback). */
    val revenueInFull: Boolean = false,
    val decidedBy: String,
    val decidedOn: LocalDate,
    val note: String? = null,
    /** The partner's name, when the decision is a partner's: the owner reads it instead of the key. */
    val partnerName: String? = null,
) {
    /** The treatment decided for an invoice of [direction]. */
    fun treatmentFor(direction: InvoiceDirection): VatTreatment? =
        when (direction) {
            InvoiceDirection.INBOUND -> inboundTreatment
            InvoiceDirection.OUTBOUND -> outboundTreatment
        }

    /** Names this decision as the basis of a classification. */
    fun describe(): Text =
        if (partnerName != null) {
            Template("supplierDecision.partner", "your decision for {partner} ({decidedOn})")
                .text("partner" to partnerName, "decidedOn" to decidedOn)
        } else if (note == null) {
            Template("supplierDecision", "your decision '{decisionKey}' ({decidedOn})")
                .text("decisionKey" to key, "decidedOn" to decidedOn)
        } else {
            Template("supplierDecision.withNote", "your decision '{decisionKey}' ({decidedOn}: {note})")
                .text("decisionKey" to key, "decidedOn" to decidedOn, "note" to note)
        }
}

/**
 * The owner's per-partner decisions. Keys are unique: two answers for one partner are a data error.
 * [aliases] map a name key to the one every name of the same partner shares, for payment matching.
 */
class SupplierMemory(
    decisions: List<SupplierDecision>,
    private val aliases: Map<String, String> = emptyMap(),
) {
    private val byKey: Map<String, SupplierDecision>

    init {
        val duplicates = decisions.groupBy { it.key }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "Supplier memory has more than one decision for $duplicates" }
        byKey = decisions.associateBy { it.key }
    }

    /** The first decision found for [keys], tried in order (most specific key first). */
    fun find(keys: List<String>): SupplierDecision? = keys.firstNotNullOfOrNull { byKey[it] }

    /** The canonical name key for a [NameKey]: its partner's, else follows an [SupplierDecision.aliasOf] once. */
    fun canonicalName(nameKey: String): String = aliases[nameKey] ?: byKey[PartnerKeys.NAME_PREFIX + nameKey]?.aliasOf ?: nameKey

    companion object {
        val EMPTY = SupplierMemory(emptyList())
    }
}

/** Builds the keys decisions are stored under: tax numbers first (stable), then the normalised name. */
object PartnerKeys {
    const val NAME_PREFIX = "NAME:"
    const val PARTNER_PREFIX = "PARTNER:"

    /** A partner the owner (or the resolution) linked: its decisions win over any printed identifier. */
    fun partner(partnerId: String): String = PARTNER_PREFIX + partnerId

    fun name(name: String): String = NAME_PREFIX + NameKey.of(name)

    fun huTaxNumber(taxNumber: String): String = "HUTAX:" + taxNumberBase(taxNumber)

    fun communityVatNumber(vatNumber: String): String = "EUVAT:" + EuMemberStates.normaliseVatNumber(vatNumber)

    fun forInvoice(invoice: InvoiceFacts): List<String> =
        forParty(invoice.partnerId, invoice.partnerHuTaxNumber, invoice.partnerCommunityVatNumber, invoice.partnerName)

    /**
     * The keys of a party: its linked partner's alone when it has one (the owner's link decides which
     * decisions apply, design §5), else its printed tax numbers, then its name.
     */
    fun forParty(
        partnerId: String?,
        huTaxNumber: String?,
        communityVatNumber: String?,
        name: String,
    ): List<String> =
        if (partnerId != null) {
            listOf(partner(partnerId))
        } else {
            listOfNotNull(
                huTaxNumber?.takeIf { it.any(Char::isDigit) }?.let(::huTaxNumber),
                communityVatNumber?.takeIf { it.isNotBlank() }?.let(::communityVatNumber),
                name(name),
            )
        }

    /**
     * The linked partner's key when the row has one; else the counterparty name (transfers), then the
     * description (card payments carry the merchant there).
     */
    fun forBank(
        transaction: BankTransaction,
        partnerId: String? = null,
    ): List<String> =
        if (partnerId != null) {
            listOf(partner(partnerId))
        } else {
            listOfNotNull(transaction.counterparty?.let(::name), name(transaction.description)).distinct()
        }
}
