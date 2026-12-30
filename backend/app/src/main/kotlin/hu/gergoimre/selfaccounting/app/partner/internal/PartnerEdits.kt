package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.partner.api.IdentifierInput
import hu.gergoimre.selfaccounting.app.partner.api.ObservedParty
import hu.gergoimre.selfaccounting.app.partner.api.PartnerCreate
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDetail
import hu.gergoimre.selfaccounting.app.partner.api.PartnerError
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerPatch
import hu.gergoimre.selfaccounting.app.partner.api.Partners
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerLookup
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.core.classify.NameKey
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentifier
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentity
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** The owner's changes to a partner: a new one, its name, kind, address or note, and its identifiers. */
@Component
class PartnerEdits(
    private val repo: PartnerRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val addressRepo: PartnerAddressRepository,
    private val taxpayerRepo: TaxpayerLookupRepository,
    private val resolver: PartnerResolver,
    private val directory: PartnerDirectory,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    /** A partner the owner made by hand (a manual invoice, a bank payer). */
    fun create(
        request: PartnerCreate,
        actor: String,
    ): PartnerDetail {
        val name = request.displayName.trim().ifEmpty { throw PartnerError.NAME_REQUIRED.exception() }
        val country =
            request.country
                ?.trim()
                ?.uppercase()
                ?.ifEmpty { null }
        val identifiers =
            (request.identifiers.map { parse(it, country) } + listOfNotNull(PartnerIdentity.parse(IdentifierKind.NAME, name)))
                .distinctBy { it.kind to it.normalised }
        val id =
            checkNotNull(
                tx.execute {
                    identifiers.filter { it.kind.strong }.forEach(::requireFree)
                    val id =
                        resolver.create(
                            ObservedParty(PrintedParty(name, country = country), null, DataSource.OWNER),
                            identifiers,
                            request.kind,
                        )
                    audit.record(actor, AuditAction.PARTNER_CREATED, Partners.SUBJECT, id, mapOf("name" to name))
                    id
                },
            )
        return directory.get(id)
    }

    /** The owner's own name, kind, country, address or note: never copied into any invoice. */
    fun patch(
        id: PartnerId,
        patch: PartnerPatch,
        actor: String,
        ifMatch: IfMatch,
    ): PartnerDetail {
        tx.executeWithoutResult {
            val row = live(id)
            ifMatch.check(row.version)
            val name = patch.displayName?.trim()?.ifEmpty { throw PartnerError.NAME_REQUIRED.exception() }
            val renamed = name != null && name != row.displayName
            val ok =
                repo.patch(
                    id,
                    row.version,
                    OwnerFields(
                        displayName = name ?: row.displayName,
                        nameKey = name?.let { NameKey.of(it).ifEmpty { it.uppercase() } } ?: row.nameKey,
                        nameSource = if (renamed) DataSource.OWNER else row.nameSource,
                        kind = patch.kind ?: row.kind,
                        country =
                            patch.country
                                ?.trim()
                                ?.uppercase()
                                ?.ifEmpty { null } ?: row.country,
                        note = patch.note?.trim() ?: row.note,
                    ),
                )
            if (!ok) IfMatch.lostRace(row.version)
            if (name != null &&
                renamed
            ) {
                PartnerIdentity.parse(IdentifierKind.NAME, name)?.let { identifierRepo.addIdentifier(id, it, DataSource.OWNER, null) }
            }
            patch.address?.takeIf { it.hasAnyPart() }?.let { addressRepo.setAddress(id, it, DataSource.OWNER, LocalDate.now(clock)) }
            audit.record(
                actor,
                AuditAction.PARTNER_CHANGED,
                Partners.SUBJECT,
                id,
                mapOf("name" to name, "kind" to patch.kind?.name, "country" to patch.country, "note" to patch.note),
            )
        }
        return directory.get(id)
    }

    /** A new identifier the owner gives the partner; one another partner holds is refused with the holder named. */
    fun addIdentifier(
        id: PartnerId,
        input: IdentifierInput,
        actor: String,
        ifMatch: IfMatch,
    ): PartnerDetail {
        tx.executeWithoutResult {
            val row = live(id)
            ifMatch.check(row.version)
            val identifier = parse(input, row.country)
            if (identifier.kind.strong) requireFree(identifier, except = id)
            identifierRepo.addIdentifier(id, identifier, DataSource.OWNER, null)
            if (identifier.kind == IdentifierKind.HU_TAX) taxpayerRepo.requestTaxpayerLookup(id)
            if (!repo.bumpVersionAt(id, row.version)) IfMatch.lostRace(row.version)
            audit.record(actor, AuditAction.PARTNER_IDENTIFIER_ADDED, Partners.SUBJECT, id, mapOf("identifier" to identifier.value))
        }
        return directory.get(id)
    }

    /**
     * The owner asks NAV again for a lookup that gave up (e.g. while the technical user lacked the
     * right): it goes back in line for the partner-taxpayer-lookup sweep. Any other state is refused.
     */
    fun lookUpTaxpayerAgain(
        id: PartnerId,
        actor: String,
        ifMatch: IfMatch,
    ): PartnerDetail {
        tx.executeWithoutResult {
            val row = live(id)
            ifMatch.check(row.version)
            if (row.taxpayerLookup != TaxpayerLookup.GAVE_UP) throw PartnerError.LOOKUP_NOT_GIVEN_UP.exception()
            taxpayerRepo.requestTaxpayerLookupAgain(id)
            audit.record(actor, AuditAction.PARTNER_TAXPAYER_LOOKUP_REQUESTED, Partners.SUBJECT, id)
        }
        return directory.get(id)
    }

    /** Removes an identifier; the partner keeps at least one name. */
    fun removeIdentifier(
        id: PartnerId,
        identifierId: UUID,
        actor: String,
        ifMatch: IfMatch,
    ): PartnerDetail {
        tx.executeWithoutResult {
            val row = live(id)
            ifMatch.check(row.version)
            val held = identifierRepo.identifiers(listOf(id))
            val removed = held.firstOrNull { it.id == identifierId } ?: throw PartnerError.IDENTIFIER_NOT_FOUND.exception()
            if (removed.identifier.kind == IdentifierKind.NAME && held.count { it.identifier.kind == IdentifierKind.NAME } == 1) {
                throw PartnerError.LAST_NAME.exception()
            }
            identifierRepo.removeIdentifier(identifierId)
            if (!repo.bumpVersionAt(id, row.version)) IfMatch.lostRace(row.version)
            audit.record(
                actor,
                AuditAction.PARTNER_IDENTIFIER_REMOVED,
                Partners.SUBJECT,
                id,
                mapOf("identifier" to removed.identifier.value),
            )
        }
        return directory.get(id)
    }

    private fun live(id: PartnerId): PartnerRow {
        val row = repo.lock(id) ?: throw PartnerError.NOT_FOUND.exception("id" to id)
        if (row.mergedInto != null) throw PartnerError.MERGED.exception("id" to id)
        return row
    }

    private fun parse(
        input: IdentifierInput,
        country: String?,
    ): PartnerIdentifier =
        PartnerIdentity.parse(input.kind, input.value, country)
            ?: throw PartnerError.IDENTIFIER_INVALID.exception(
                "kind" to Catalog.text("partner.identifierKind.${input.kind.name}"),
                "value" to input.value,
            )

    private fun requireFree(
        identifier: PartnerIdentifier,
        except: PartnerId? = null,
    ) {
        val holder = (identifierRepo.holders(listOf(identifier)) - setOfNotNull(except)).firstOrNull() ?: return
        val name = repo.find(holder)?.displayName
        throw PartnerError.IDENTIFIER_TAKEN.exception("value" to identifier.value, "partner" to name, "partnerId" to holder)
    }
}
