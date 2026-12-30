package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.partner.api.MergeSide
import hu.gergoimre.selfaccounting.app.partner.api.ObservedParty
import hu.gergoimre.selfaccounting.app.partner.api.PartnerError
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.events.PartnerSplitOff
import hu.gergoimre.selfaccounting.app.partner.events.PartnersMerged
import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentity
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * Merging two partners into one and splitting one off (design §4.6). A merge moves the absorbed
 * partner's identifiers, addresses and decisions to the survivor and keeps the absorbed one as a
 * tombstone, so its old links still resolve; a decision both hold differently is never chosen by
 * the app. There is no un-merge: a wrong merge is undone by splitting the invoices off again.
 */
@Component
class PartnerMerges(
    private val repo: PartnerRepository,
    private val decisionRepo: PartnerDecisionRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val mergeRepo: PartnerMergeRepository,
    private val resolver: PartnerResolver,
    private val suggestions: PartnerMergeSuggestions,
    private val audit: AuditLog,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
) {
    /**
     * Merges [absorbedId] into [survivorId]. [ifMatch] is the survivor's version the owner saw and
     * [absorbedVersion] the absorbed one's (both null for an answered question); [keep] says whose
     * value stays for each decision the two hold differently.
     */
    fun merge(
        survivorId: PartnerId,
        absorbedId: PartnerId,
        keep: Map<DecisionField, MergeSide>,
        actor: String,
        ifMatch: IfMatch?,
        absorbedVersion: Int?,
    ) {
        if (survivorId == absorbedId) throw PartnerError.MERGE_SELF.exception()
        tx.executeWithoutResult {
            val survivor = live(survivorId)
            val absorbed = live(absorbedId)
            ifMatch?.check(survivor.version)
            if (absorbedVersion != null && absorbedVersion != absorbed.version) IfMatch.lostRace(absorbedVersion)
            val kept = decisionRepo.decisions(listOf(survivorId)).associateBy { it.field }
            val moving = decisionRepo.decisions(listOf(absorbedId))
            val conflicts = moving.filter { d -> kept[d.field]?.let { it.value != d.value } == true && d.field !in keep }
            if (conflicts.isNotEmpty()) {
                throw PartnerError.MERGE_CONFLICT.exception("fields" to conflicts.joinToString { it.field.name })
            }
            val identifiers = identifierRepo.identifiers(listOf(absorbedId))
            for (decision in moving) {
                val stays = kept[decision.field] != null && keep[decision.field] != MergeSide.ABSORBED
                if (stays) decisionRepo.clearDecision(absorbedId, decision.field) else decisionRepo.moveDecision(decision, survivorId)
            }
            identifiers.forEach { identifier -> identifierRepo.moveIdentifier(identifier, survivorId) }
            mergeRepo.moveAddresses(absorbedId, survivorId)
            absorbed.note?.let { note -> repo.setNote(survivorId, listOfNotNull(survivor.note, note).joinToString("\n")) }
            if (survivor.provisional && !absorbed.provisional) repo.setProvisional(survivorId, false)
            mergeRepo.markMerged(absorbedId, survivorId, actor)
            repo.bumpVersion(survivorId)
            events.publish { stamp -> PartnersMerged(survivorId, absorbedId, actor, stamp.eventId, stamp.occurredAt) }
            audit.record(
                actor,
                AuditAction.PARTNERS_MERGED,
                SUBJECT,
                survivorId,
                mapOf(
                    "absorbedId" to absorbedId.toString(),
                    "absorbedName" to absorbed.displayName,
                    "identifiers" to identifiers.map { "${it.identifier.kind}:${it.identifier.value}" },
                    "decisions" to moving.associate { it.field.name to it.value },
                    "keep" to keep.mapKeys { it.key.name },
                ),
            )
        }
        suggestions.answerWithMerge(survivorId, absorbedId, actor)
    }

    /**
     * A new partner named [displayName] with the identifiers [identifierIds] moved off [sourceId]; the
     * invoices [invoiceIds] are relinked to it by the invoice module, as the owner's choice.
     */
    fun split(
        sourceId: PartnerId,
        displayName: String,
        invoiceIds: List<UUID>,
        identifierIds: List<UUID>,
        actor: String,
        ifMatch: IfMatch,
    ): PartnerId =
        checkNotNull(
            tx.execute {
                val source = live(sourceId)
                ifMatch.check(source.version)
                val name = displayName.trim().ifEmpty { throw PartnerError.NAME_REQUIRED.exception() }
                if (invoiceIds.isEmpty() && identifierIds.isEmpty()) throw PartnerError.SPLIT_EMPTY.exception()
                val held = identifierRepo.identifiers(listOf(sourceId))
                val moving =
                    identifierIds.map { id ->
                        held.firstOrNull { it.id == id }
                            ?: throw PartnerError.IDENTIFIER_NOT_FOUND.exception()
                    }
                if (held.none { it.identifier.kind == IdentifierKind.NAME && it !in moving }) throw PartnerError.LAST_NAME.exception()
                val ownName = listOfNotNull(PartnerIdentity.parse(IdentifierKind.NAME, name))
                val created =
                    resolver.create(ObservedParty(PrintedParty(name), null, DataSource.OWNER), ownName, source.kind)
                moving.forEach { identifierRepo.moveIdentifier(it, created) }
                repo.bumpVersion(sourceId)
                events.publish { stamp -> PartnerSplitOff(sourceId, created, invoiceIds, actor, stamp.eventId, stamp.occurredAt) }
                audit.record(
                    actor,
                    AuditAction.PARTNER_SPLIT_OFF,
                    SUBJECT,
                    created,
                    mapOf(
                        "sourcePartnerId" to sourceId.toString(),
                        "invoiceIds" to invoiceIds.map { it.toString() },
                        "identifiers" to moving.map { it.identifier.value },
                    ),
                )
                created
            },
        )

    private fun live(id: PartnerId): PartnerRow {
        val row = repo.lock(id) ?: throw PartnerError.NOT_FOUND.exception("id" to id)
        if (row.mergedInto != null) throw PartnerError.MERGED.exception("id" to id)
        return row
    }

    private companion object {
        const val SUBJECT = PartnerMergeSuggestions.SUBJECT
    }
}
