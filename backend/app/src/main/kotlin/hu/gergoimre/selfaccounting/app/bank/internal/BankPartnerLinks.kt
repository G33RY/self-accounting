package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankError
import hu.gergoimre.selfaccounting.app.bank.api.BankPartnerBasis
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.Partners
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.core.bank.BankFormat
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.partner.CardMerchant
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * Which partner a bank row is with (design §4.5): the owner's choice; else the partner of the
 * invoice it pays; else the one partner known by its counterparty name (a card payment: by the
 * longest of its merchant's names a partner holds, [Partners.holdersOfMerchant]). A name several
 * partners share links nothing. A bank row never makes a partner.
 */
@Component
class BankPartnerLinks(
    private val links: BankPartnerRepository,
    private val transactions: BankTransactionRepository,
    private val invoices: Invoices,
    private val partners: Partners,
    private val decisions: PartnerDecisions,
    private val tx: TransactionTemplate,
) {
    /** The partners' decisions as core's memory, for the bank classifier. */
    fun memory(): SupplierMemory = decisions.memory()

    /**
     * The partner whose decisions apply to the row whatever it prints: the one the owner chose, else
     * the one its names find. Not the paid invoice's: paying a purchase already makes the row a
     * business expense ([InvoicePaymentAssignment]).
     */
    fun decidingPartner(row: StoredBankTransaction): String? =
        (row.partnerLink?.takeIf { it.basis == BankPartnerBasis.OWNER }?.partnerId ?: byName(row))?.toString()

    /**
     * Remembers [category] for the row's partner: the one the owner chose, which also learns the
     * row's name (a card payment's merchant, [CardMerchant.merchant]); else the partner of the
     * invoice it pays; else the one partner known by the row's name, made when nobody is (an own
     * account for an own transfer). A name several partners share is not remembered: nobody can
     * tell whose.
     */
    fun remember(
        row: StoredBankTransaction,
        category: BankCategory,
        chosen: PartnerId?,
        actor: String,
    ) {
        tx.executeWithoutResult {
            val name = cardMerchant(row)?.let(CardMerchant::merchant) ?: names(row).first()
            val seenOn = row.bookedAt.toLocalDate()
            val partner =
                if (chosen != null) {
                    partners.canonical(chosen)?.also { partners.rememberName(it, name, seenOn) }
                } else if (row.partnerLink?.basis == BankPartnerBasis.INVOICE) {
                    partners.canonical(row.partnerLink.partnerId)
                } else {
                    partners.forBankName(name, seenOn, ownAccount = category == BankCategory.OWN_TRANSFER)
                }
            partner?.let { decisions.remember(it, mapOf(DecisionField.BANK_CATEGORY to category.name), null, actor) }
        }
    }

    /** Links every row paying [invoice] again, in the caller's transaction. */
    fun relinkPaying(invoice: InvoiceId) = transactions.findAll(links.paying(invoice)).forEach(::relink)

    /**
     * Works the link out again for [row] (with the invoice it pays now), in the caller's transaction;
     * the partner it is linked to afterwards.
     */
    fun relink(row: StoredBankTransaction): PartnerId? {
        val stored = row.partnerLink
        if (stored?.basis == BankPartnerBasis.OWNER) {
            links.markResolved(row.id)
            return stored.partnerId
        }
        val (partner, basis) = automatic(row.invoiceId, row)
        if (partner == stored?.partnerId && basis == stored?.basis) {
            links.markResolved(row.id)
            return partner
        }
        val moved = partner != stored?.partnerId
        links.set(row.id, partner, basis, null, bumpVersion = moved && links.wasResolved(row.id))
        return partner
    }

    /**
     * The owner's choice in the PATCH that confirms the row (which grows its version itself): a
     * partner is linked as the owner's, none hands the link back to the automatic one.
     */
    fun choose(
        row: StoredBankTransaction,
        invoiceId: InvoiceId?,
        partnerId: PartnerId?,
        actor: String,
    ) {
        if (partnerId == null) {
            val (partner, basis) = automatic(invoiceId, row)
            links.set(row.id, partner, basis, null, bumpVersion = false)
            return
        }
        val target = partners.canonical(partnerId) ?: throw BankError.PARTNER_NOT_FOUND.exception("id" to partnerId)
        links.set(row.id, target, BankPartnerBasis.OWNER, actor, bumpVersion = false)
    }

    private fun automatic(
        invoiceId: InvoiceId?,
        row: StoredBankTransaction,
    ): Pair<PartnerId?, BankPartnerBasis?> {
        invoiceId?.let(invoices::find)?.partnerLink?.let { return it.partnerId to BankPartnerBasis.INVOICE }
        return byName(row)?.let { it to BankPartnerBasis.NAME } ?: (null to null)
    }

    /** The one partner the row's names find; null when none does or several do. */
    private fun byName(row: StoredBankTransaction): PartnerId? {
        cardMerchant(row)?.let { return partners.holdersOfMerchant(it).singleOrNull() }
        // The first name any partner holds decides: a description is tried only when nobody has the counterparty's name.
        return names(row).firstNotNullOfOrNull { name -> partners.holdersOfName(name).takeIf { it.isNotEmpty() } }?.singleOrNull()
    }

    /** A card payment's merchant as the card network printed it; null for any other row. */
    private fun cardMerchant(row: StoredBankTransaction): String? =
        (row.counterparty ?: row.description).takeIf { BankFormat.of(row.bank)?.isCard(row.type) == true }

    /** The names a row goes by: its counterparty, then its description (card payments carry the merchant there). */
    fun names(row: StoredBankTransaction): List<String> =
        listOfNotNull(row.counterparty?.takeIf { it.isNotBlank() }, row.description).distinct()
}
