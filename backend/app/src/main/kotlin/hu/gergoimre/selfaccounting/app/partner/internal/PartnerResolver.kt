package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.ObservedParty
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerKind
import hu.gergoimre.selfaccounting.app.partner.api.PartnerResolution
import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.core.classify.NameKey
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.LinkBasis
import hu.gergoimre.selfaccounting.core.partner.MasterData
import hu.gergoimre.selfaccounting.core.partner.Observed
import hu.gergoimre.selfaccounting.core.partner.PartnerCandidate
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentifier
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentity
import hu.gergoimre.selfaccounting.core.partner.Resolution
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/**
 * Stores what core's [PartnerIdentity] decides about a printed party: the link, the identifiers the
 * partner gains, its newer name and address, a new partner, and the "same partner?" questions. Runs
 * inside the caller's transaction.
 */
@Component
class PartnerResolver(
    private val repo: PartnerRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val addressRepo: PartnerAddressRepository,
    private val taxpayerRepo: TaxpayerLookupRepository,
    private val suggestions: PartnerMergeSuggestions,
    transactionManager: PlatformTransactionManager,
) {
    /** A savepoint in the caller's transaction: a partner another writer created first is found instead of failing it. */
    private val savepoint =
        TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_NESTED }

    fun resolve(observed: ObservedParty): PartnerResolution = resolve(observed, retried = false)

    private fun resolve(
        observed: ObservedParty,
        retried: Boolean,
    ): PartnerResolution {
        val identifiers = PartnerIdentity.identifiersOf(observed.party)
        if (identifiers.isEmpty()) return PartnerResolution.NOBODY
        val holders = identifierRepo.holders(identifiers)
        val held = identifierRepo.identifiers(holders).groupBy { it.partnerId }
        val candidates = holders.map { id -> PartnerCandidate(id.toString(), held[id].orEmpty().map { it.identifier }.toSet()) }
        return when (val resolution = PartnerIdentity.resolve(observed.party, candidates)) {
            Resolution.Nobody -> {
                PartnerResolution.NOBODY
            }

            is Resolution.Ambiguous -> {
                PartnerResolution(null, null, resolution.candidates.map(::partnerId))
            }

            is Resolution.Link -> {
                val id = partnerId(resolution.partnerId)
                val holds = held[id].orEmpty().map { it.identifier }
                val recorded = identifiers.filter { i -> holds.any { it.sameAs(i) } || resolution.added.any { it.sameAs(i) } }
                update(id, observed, recorded)
                resolution.mergeSuggestions.forEach { suggestions.suggest(id, partnerId(it)) }
                PartnerResolution(id, resolution.basis)
            }

            is Resolution.Create -> {
                val id =
                    createFirst(observed, resolution.identifiers) ?: run {
                        // Another writer created the partner since the identifiers were read: link to theirs.
                        check(!retried) { "a partner holding ${resolution.identifiers} was created and gone again" }
                        return resolve(observed, retried = true)
                    }
                resolution.mergeSuggestions.forEach { suggestions.suggest(id, partnerId(it)) }
                PartnerResolution(id, if (identifiers.any { it.kind.strong }) LinkBasis.IDENTIFIER else LinkBasis.NAME)
            }
        }
    }

    /** [create], or null when another writer's partner holds one of the strong [identifiers] by now (the unique index decides). */
    private fun createFirst(
        observed: ObservedParty,
        identifiers: List<PartnerIdentifier>,
    ): PartnerId? =
        try {
            savepoint.execute { create(observed, identifiers, observed.kindIfNew) }
        } catch (taken: DuplicateKeyException) {
            if (!PartnerIdentifierRepository.isStrongIdentifierTaken(taken)) throw taken
            null
        }

    /** A new partner from [observed], holding [identifiers]; named by the printed name, else its first identifier. */
    fun create(
        observed: ObservedParty,
        identifiers: List<PartnerIdentifier>,
        kind: PartnerKind = PartnerKind.BUSINESS,
    ): PartnerId {
        val printed =
            observed.party.name
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val displayName = printed ?: identifiers.first().value
        val strong = identifiers.any { it.kind.strong }
        val id =
            repo.insert(
                NewPartner(
                    displayName = displayName,
                    nameKey = NameKey.of(displayName).ifEmpty { displayName.uppercase() },
                    nameSource = observed.origin,
                    nameAsOf = observed.seenOn,
                    kind = kind,
                    country = country(observed, identifiers),
                    provisional = observed.provisional && !strong,
                    lookUpTaxpayer = identifiers.any { it.kind == IdentifierKind.HU_TAX },
                ),
            )
        identifiers.forEach { identifierRepo.addIdentifier(id, it, observed.origin, observed.seenOn) }
        observed.address?.takeIf { it.hasAnyPart() }?.let { addressRepo.setAddress(id, it, observed.origin, observed.seenOn) }
        return id
    }

    /**
     * A link updates the partner's history (design §4.2 step 4): the identifiers seen and when, a newer
     * name or address from a source at least as strong (never over the owner's own), and a provisional
     * partner stays once anything confirmed links to it.
     */
    private fun update(
        id: PartnerId,
        observed: ObservedParty,
        identifiers: List<PartnerIdentifier>,
    ) {
        val row = checkNotNull(repo.lock(id)) { "partner $id is gone" }
        val before = identifierRepo.identifiers(listOf(id)).map { it.identifier }
        identifiers.forEach { identifierRepo.addIdentifier(id, it, observed.origin, observed.seenOn) }
        val gained = identifiers.filter { i -> before.none { it.sameAs(i) } }
        if (gained.any { it.kind == IdentifierKind.HU_TAX }) taxpayerRepo.requestTaxpayerLookup(id)
        country(observed, identifiers)?.let { repo.setCountryIfMissing(id, it) }
        val seen = Observed(observed.origin, observed.seenOn)
        val name =
            observed.party.name
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        if (name != null && name != row.displayName && MasterData.replaces(seen, Observed(row.nameSource, row.nameAsOf))) {
            repo.setName(id, name, NameKey.of(name).ifEmpty { name.uppercase() }, observed.origin, observed.seenOn)
        }
        observed.address?.takeIf { it.hasAnyPart() }?.let { address -> recordAddress(row, address, observed.origin, observed.seenOn) }
        if (row.provisional && (observed.confirmed || !observed.provisional)) repo.confirm(id)
        if (gained.isNotEmpty()) repo.bumpVersion(id)
    }

    /** Keeps every reading; the current address moves only to a newer one from a source at least as strong. */
    fun recordAddress(
        row: PartnerRow,
        address: PostalAddress,
        source: DataSource,
        asOf: LocalDate?,
    ) {
        val current = row.addressSource?.let { Observed(it, row.addressAsOf) }
        if (address != row.address && MasterData.replaces(Observed(source, asOf), current)) {
            addressRepo.setAddress(row.id, address, source, asOf)
        } else {
            addressRepo.addAddressReading(row.id, address, source, asOf)
        }
    }

    private fun country(
        observed: ObservedParty,
        identifiers: List<PartnerIdentifier>,
    ): String? =
        observed.party.country
            ?.trim()
            ?.uppercase()
            ?.takeIf { it.length == 2 }
            ?: identifiers.firstNotNullOfOrNull(PartnerIdentity::countryOf)

    private fun partnerId(raw: String) = PartnerId(UUID.fromString(raw))
}
