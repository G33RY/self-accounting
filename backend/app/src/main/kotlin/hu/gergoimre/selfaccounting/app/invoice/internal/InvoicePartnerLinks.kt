package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceError
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePartnerBasis
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.PartnerChoice
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.invoice.api.ownNumbers
import hu.gergoimre.selfaccounting.app.invoice.events.InvoicePartnerChanged
import hu.gergoimre.selfaccounting.app.partner.api.ObservedParty
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerResolution
import hu.gergoimre.selfaccounting.app.partner.api.Partners
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.LinkBasis
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * Which partner an invoice is with. Worked out from the printed party (the side that is not the
 * owner) whenever the invoice arrives or its printed party changes, unless the owner chose the
 * partner: an owner's choice is never replaced automatically. The printed fields themselves are never
 * written from a partner.
 */
@Component
class InvoicePartnerLinks(
    private val repo: Invoices,
    private val links: InvoicePartnerRepository,
    private val partners: Partners,
    private val props: AppProperties,
    private val events: DomainEvents,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    /** Links the invoice to the partner its printed party is, in a transaction of its own; the partner linked. */
    fun resolve(id: InvoiceId): PartnerId? = tx.execute { resolveIn(repo.existing(id)) }

    /** The printed party on the partner's side; null when it is the owner's own numbers or nothing is printed. */
    fun party(invoice: Invoice): PrintedParty? {
        val party =
            if (invoice.partnerIsSupplier) {
                PrintedParty(
                    invoice.supplierName,
                    invoice.supplierTaxNumber,
                    invoice.supplierEuVatNumber,
                    invoice.supplierCountry,
                    invoice.supplierGroupMemberTaxNumber,
                )
            } else {
                PrintedParty(
                    invoice.customerName,
                    invoice.customerTaxNumber,
                    invoice.customerEuVatNumber,
                    invoice.customerCountry,
                    invoice.customerGroupMemberTaxNumber,
                )
            }
        if (props.ownNumbers.isOwn(party.taxNumber, party.euVatNumber)) return null
        return party.takeIf { listOf(it.name, it.taxNumber, it.euVatNumber).any { v -> !v.isNullOrBlank() } }
    }

    private fun resolveIn(invoice: Invoice): PartnerId? {
        val stored = checkNotNull(links.lock(invoice.id)) { "invoice ${invoice.id} is gone" }
        if (stored.basis == InvoicePartnerBasis.OWNER) {
            links.markResolved(invoice.id)
            return stored.partnerId
        }
        val resolution = resolution(invoice)
        val basis =
            when (resolution.basis) {
                LinkBasis.IDENTIFIER -> InvoicePartnerBasis.IDENTIFIER
                LinkBasis.NAME -> InvoicePartnerBasis.NAME
                null -> null
            }
        if (resolution.partnerId == stored.partnerId && basis == stored.basis) {
            links.markResolved(invoice.id)
            return resolution.partnerId
        }
        val moved = resolution.partnerId != stored.partnerId
        links.set(invoice.id, resolution.partnerId, basis, null, bumpVersion = moved && stored.resolvedAt != null)
        if (moved) changed(invoice.id, stored.partnerId, resolution.partnerId)
        return resolution.partnerId
    }

    /** NAV does not name a private customer (customerVatStatus PRIVATE_PERSON): such sales go to one system partner. */
    private fun resolution(invoice: Invoice): PartnerResolution {
        val privateCustomer =
            !invoice.partnerIsSupplier && invoice.customerVatStatus == CustomerVatStatus.PRIVATE_PERSON &&
                invoice.customerName.isNullOrBlank()
        if (privateCustomer) return PartnerResolution(partners.privatePersons(), LinkBasis.IDENTIFIER)
        val party = party(invoice) ?: return PartnerResolution.NOBODY
        val unconfirmedReading = invoice.verification == Verification.AI_UNVERIFIED
        return partners.resolve(
            ObservedParty(
                party = party,
                seenOn = invoice.issueDate,
                origin = if (invoice.source == InvoiceSourceKind.NAV) DataSource.NAV else DataSource.CLAUDE,
                address = if (invoice.partnerIsSupplier) invoice.supplierAddress else invoice.customerAddress,
                provisional = unconfirmedReading,
                confirmed = !unconfirmedReading,
            ),
        )
    }

    /**
     * The owner's choice of partner, in the caller's transaction: a chosen partner is linked as the
     * owner's (needing a reason when the printed tax number is another partner's); no partner
     * hands the link back to the automatic resolution. True when the partner changed.
     */
    fun choose(
        invoice: Invoice,
        choice: PartnerChoice,
        actor: String,
    ): Boolean {
        val stored = checkNotNull(links.lock(invoice.id)) { "invoice ${invoice.id} is gone" }
        val chosen = choice.partnerId?.let { PartnerId(it) }
        if (chosen == null) {
            if (stored.basis != InvoicePartnerBasis.OWNER) return false
            links.set(invoice.id, null, null, null, bumpVersion = true)
            resolveIn(repo.existing(invoice.id))
            val now = links.lock(invoice.id)?.partnerId
            record(invoice.id, stored.partnerId, now, choice.reason, actor)
            if (now == null && stored.partnerId != null) changed(invoice.id, stored.partnerId, null)
            return now != stored.partnerId
        }
        val target = partners.canonical(chosen) ?: throw InvoiceError.PARTNER_NOT_FOUND.exception("id" to chosen)
        if (stored.partnerId == target && stored.basis == InvoicePartnerBasis.OWNER) return false
        val printedHolders = party(invoice)?.let(partners::holdersOfStrongIdentifiers).orEmpty()
        val reason = choice.reason?.trim()?.ifEmpty { null }
        if (printedHolders.isNotEmpty() && target !in printedHolders && reason == null) {
            throw InvoiceError.PARTNER_NEEDS_REASON.exception("id" to invoice.id)
        }
        links.set(invoice.id, target, InvoicePartnerBasis.OWNER, actor, bumpVersion = true)
        record(invoice.id, stored.partnerId, target, reason, actor)
        if (stored.partnerId != target) changed(invoice.id, stored.partnerId, target)
        return stored.partnerId != target
    }

    /** Moves every invoice of a merged partner to the partner it became part of. */
    fun repoint(
        from: PartnerId,
        to: PartnerId,
    ): List<InvoiceId> = checkNotNull(tx.execute { links.repoint(from, to) })

    /** The owner split [created] off [source]: the named invoices still with the source move to it, as the owner's choice. */
    fun splitOff(
        source: PartnerId,
        created: PartnerId,
        invoices: List<InvoiceId>,
        actor: String,
    ) {
        tx.executeWithoutResult {
            // An invoice moved elsewhere since the owner chose it stays where it is now.
            for (id in invoices.filter { links.lock(it)?.partnerId == source }) {
                links.set(id, created, InvoicePartnerBasis.OWNER, actor, bumpVersion = true)
                record(id, source, created, null, actor)
                changed(id, source, created)
            }
        }
    }

    private fun changed(
        id: InvoiceId,
        from: PartnerId?,
        to: PartnerId?,
    ) {
        events.publish { stamp -> InvoicePartnerChanged(id, from, to, stamp.eventId, stamp.occurredAt) }
        // A partner made from a misread name goes once its last invoice moved away.
        from?.let(partners::releaseIfUnused)
    }

    private fun record(
        id: InvoiceId,
        from: PartnerId?,
        to: PartnerId?,
        reason: String?,
        actor: String,
    ) = audit.record(
        actor,
        AuditAction.INVOICE_PARTNER_CHANGED,
        "invoice",
        id,
        mapOf("fromPartnerId" to from?.toString(), "toPartnerId" to to?.toString(), "reason" to reason),
    )
}
