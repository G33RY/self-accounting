package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerAddressRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerDecisionRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerIdentifierRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerMergeRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerMergeSuggestions
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerMerges
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerResolver
import hu.gergoimre.selfaccounting.app.partner.internal.TaxpayerLookupRepository
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.core.partner.CardMerchant
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentity
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDate

/**
 * Who a printed party or a bank name is, for the modules that link their rows to partners (invoice,
 * bank, seed). The partner module never writes their rows, so a partner's name or address never
 * rewrites what an invoice printed.
 */
@Service
class Partners(
    private val repo: PartnerRepository,
    private val mergeRepo: PartnerMergeRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val decisionRepo: PartnerDecisionRepository,
    private val resolver: PartnerResolver,
    private val references: List<PartnerReferences>,
) {
    /**
     * Who [observed] is (design §4.2): an existing partner (which learns the identifiers, name and
     * address it was seen with), a new one, or nobody when the name is several partners'. Runs in the
     * caller's transaction, with the link the caller stores.
     */
    fun resolve(observed: ObservedParty): PartnerResolution = resolver.resolve(observed)

    /** The one system partner of private customers NAV does not name, made on first use. */
    fun privatePersons(): PartnerId =
        repo.privatePersons() ?: resolver.create(
            ObservedParty(PrintedParty(PRIVATE_PERSONS_NAME), null, DataSource.NAV),
            listOfNotNull(PartnerIdentity.parse(IdentifierKind.NAME, PRIVATE_PERSONS_NAME)),
            PartnerKind.PRIVATE_PERSON,
        )

    /** The live partner [id] is, following merges; null for an id that never was a partner. */
    fun canonical(id: PartnerId): PartnerId? = mergeRepo.canonical(id)

    /** The live partners among [ids], by id. */
    fun refs(ids: Collection<PartnerId>): Map<PartnerId, PartnerRef> =
        repo.findAll(ids.toSet()).associate { it.id to PartnerRef(it.id, it.displayName, it.kind) }

    /** The live partners holding any strong identifier [party] prints. */
    fun holdersOfStrongIdentifiers(party: PrintedParty): Set<PartnerId> =
        identifierRepo.holders(PartnerIdentity.identifiersOf(party).filter { it.kind.strong })

    /** The live partners known by [name]; a bank row links only when there is exactly one. */
    fun holdersOfName(name: String?): Set<PartnerId> =
        identifierRepo.holders(listOfNotNull(PartnerIdentity.parse(IdentifierKind.NAME, name.orEmpty())))

    /**
     * The live partners known by the longest of a card merchant's names that any partner holds, a
     * name or a known-as one ([CardMerchant.names]); a card payment links only when there
     * is exactly one.
     */
    fun holdersOfMerchant(descriptor: String): Set<PartnerId> =
        CardMerchant
            .names(descriptor)
            .asSequence()
            .map { identifierRepo.holders(listOf(it)) }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

    /**
     * The partner a bank name is remembered for: the one partner known by it, else a new one (an
     * own account for [ownAccount]); null when the name is blank or several partners have it.
     */
    fun forBankName(
        name: String,
        seenOn: LocalDate,
        ownAccount: Boolean,
    ): PartnerId? {
        val identifier = PartnerIdentity.parse(IdentifierKind.NAME, name) ?: return null
        val holders = identifierRepo.holders(listOf(identifier))
        return when (holders.size) {
            0 -> {
                resolver.create(
                    ObservedParty(PrintedParty(name), seenOn, DataSource.BANK),
                    listOf(identifier),
                    if (ownAccount) PartnerKind.OWN_ACCOUNT else PartnerKind.BUSINESS,
                )
            }

            1 -> {
                holders.single().also { identifierRepo.addIdentifier(it, identifier, DataSource.BANK, seenOn) }
            }

            else -> {
                null
            }
        }
    }

    /** The partner is also known by the bank's [name] (a card descriptor, a payer's spelling). */
    fun rememberName(
        partner: PartnerId,
        name: String,
        seenOn: LocalDate,
    ) {
        val identifier = PartnerIdentity.parse(IdentifierKind.NAME, name) ?: return
        identifierRepo.addIdentifier(partner, identifier, DataSource.BANK, seenOn)
        repo.bumpVersion(partner)
    }

    /**
     * Removes a partner made from a reading nobody confirmed once nothing refers to it any more (a
     * misread name corrected before confirming), so misreadings never pile up. In the caller's
     * transaction, after the caller moved its own row away.
     */
    fun releaseIfUnused(id: PartnerId) {
        val row = repo.lock(id) ?: return
        if (!row.provisional || row.mergedInto != null) return
        if (decisionRepo.decisions(listOf(id)).isNotEmpty() || references.any { it.count(id) > 0 }) return
        repo.delete(id)
    }

    companion object {
        const val SUBJECT = "partner"

        /** Stored as data; the frontend names the PRIVATE_PERSON kind in the owner's language. */
        const val PRIVATE_PERSONS_NAME = "Private individuals (not identified)"
    }
}
