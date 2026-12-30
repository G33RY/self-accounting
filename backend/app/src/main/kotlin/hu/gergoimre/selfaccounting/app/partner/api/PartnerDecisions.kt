package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.partner.events.PartnerDecisionsChanged
import hu.gergoimre.selfaccounting.app.partner.internal.DecisionValues
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerDecisionRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerIdentifierRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerRepository
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerResolver
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.Decided
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.partner.KnownPartner
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentity
import hu.gergoimre.selfaccounting.core.partner.PartnerProjection
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDate

/** One partner's decisions from the owner's decisions file, written field by field. */
data class SeededDecisions(
    val party: PrintedParty,
    val values: Map<DecisionField, String>,
    val note: String?,
    /** A bank name of the owner's own accounts: its partner is an own account, never listed with the others. */
    val ownAccount: Boolean = false,
)

/** What a seed run did: the fields it wrote, and those it kept because someone other than a seed decided them. */
data class SeedOutcome(
    val written: Int,
    val kept: List<String>,
)

/**
 * The owner's decisions about partners, one per field with who decided it, and their projection as
 * core's [SupplierMemory] for the classifiers. Every change publishes [PartnerDecisionsChanged], on
 * which the invoice and bank modules sort their open rows again.
 */
@Service
class PartnerDecisions(
    private val repo: PartnerRepository,
    private val identifierRepo: PartnerIdentifierRepository,
    private val decisionRepo: PartnerDecisionRepository,
    private val resolver: PartnerResolver,
    private val audit: AuditLog,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) : DueOnIssueSuppliers {
    /** Every live partner's decisions as core's memory: under the partner's id, its strong identifiers and its unshared names. */
    fun memory(): SupplierMemory {
        val partners = repo.live()
        val identifiers = identifierRepo.allIdentifiers().groupBy { it.partnerId }
        val decisions = decisionRepo.allDecisions().groupBy { it.partnerId }
        return PartnerProjection.memory(
            partners.map { p ->
                KnownPartner(
                    id = p.id.toString(),
                    displayName = p.displayName,
                    identifiers = identifiers[p.id].orEmpty().map { it.identifier },
                    decisions =
                        decisions[p.id].orEmpty().associate {
                            it.field to Decided(it.value, it.decidedBy, it.decidedAt.atZoneSameInstant(clock.zone).toLocalDate(), it.note)
                        },
                )
            },
        )
    }

    override fun dueOnIssue(partner: PartnerId): Boolean =
        decisionRepo.decisions(listOf(partner)).any { it.field == DecisionField.DUE_ON_ISSUE && it.value == "true" }

    fun forPartner(id: PartnerId): List<PartnerDecisionView> =
        decisionRepo.decisions(listOf(id)).map { PartnerDecisionView(it.field, it.value, it.note, it.decidedBy, it.decidedAt) }

    /**
     * Remembers [values] for the partner (an answered question, a bank row the owner categorised),
     * each checked for its field, in the caller's transaction or its own.
     */
    fun remember(
        partner: PartnerId,
        values: Map<DecisionField, String>,
        note: String?,
        actor: String,
    ) {
        tx.executeWithoutResult {
            val checked = values.mapValues { (field, value) -> DecisionValues.normalised(field, value) }
            val before = current(partner)
            checked.forEach { (field, value) -> decisionRepo.setDecision(partner, field, value, note, actor) }
            repo.bumpVersion(partner)
            changed(partner, before, checked, actor)
        }
    }

    /** The owner's edit on the partner page: the fields given are set, a field given as null is cleared. */
    fun update(
        partner: PartnerId,
        update: DecisionsUpdate,
        actor: String,
        ifMatch: IfMatch,
    ): List<PartnerDecisionView> {
        tx.executeWithoutResult {
            val row = repo.lock(partner) ?: throw PartnerError.NOT_FOUND.exception("id" to partner)
            if (row.mergedInto != null) throw PartnerError.MERGED.exception("id" to partner)
            ifMatch.check(row.version)
            val checked = update.decisions.mapValues { (field, value) -> value?.let { DecisionValues.normalised(field, it) } }
            val note = update.note?.trim()?.ifEmpty { null }
            val before = current(partner)
            checked.forEach { (field, value) ->
                if (value ==
                    null
                ) {
                    decisionRepo.clearDecision(partner, field)
                } else {
                    decisionRepo.setDecision(partner, field, value, note, actor)
                }
            }
            if (!repo.bumpVersionAt(partner, row.version)) IfMatch.lostRace(row.version)
            changed(partner, before, checked, actor)
        }
        return forPartner(partner)
    }

    /**
     * Writes a decisions-file entry to its partner (found as a printed party is, else made), field by
     * field; a field someone other than a seed decided ([seedActor] says who is a seed) is kept.
     */
    fun seed(
        entry: SeededDecisions,
        actor: String,
        seedActor: (String) -> Boolean,
    ): SeedOutcome =
        checkNotNull(
            tx.execute {
                val kind = if (entry.ownAccount) PartnerKind.OWN_ACCOUNT else PartnerKind.BUSINESS
                val observed = ObservedParty(entry.party, LocalDate.now(clock), DataSource.SEED, kindIfNew = kind)
                // A name several partners share is not guessed between: the entry gets a partner of its own.
                val partner =
                    resolver.resolve(observed).partnerId
                        ?: resolver.create(observed, PartnerIdentity.identifiersOf(entry.party), kind)
                val existing = decisionRepo.decisions(listOf(partner)).associateBy { it.field }
                val (kept, written) = entry.values.keys.partition { field -> existing[field]?.let { !seedActor(it.decidedBy) } == true }
                written.forEach { field ->
                    decisionRepo.setDecision(
                        partner,
                        field,
                        DecisionValues.normalised(field, checkNotNull(entry.values[field])),
                        entry.note,
                        actor,
                    )
                }
                if (written.isNotEmpty()) {
                    repo.bumpVersion(partner)
                    events.publish { stamp -> PartnerDecisionsChanged(partner, written.toSet(), actor, stamp.eventId, stamp.occurredAt) }
                }
                SeedOutcome(written.size, kept.map { "${entry.party.name}: ${it.name}" })
            },
        )

    private fun current(partner: PartnerId): Map<DecisionField, String> =
        decisionRepo.decisions(listOf(partner)).associate { it.field to it.value }

    /** Tells the other modules and the log what [after] changed from [before]; a field given its own value again is no change. */
    private fun changed(
        partner: PartnerId,
        before: Map<DecisionField, String>,
        after: Map<DecisionField, String?>,
        actor: String,
    ) {
        val moved = after.filter { (field, value) -> before[field] != value }
        if (moved.isEmpty()) return
        events.publish { stamp -> PartnerDecisionsChanged(partner, moved.keys, actor, stamp.eventId, stamp.occurredAt) }
        audit.record(
            actor,
            AuditAction.PARTNER_DECISIONS_CHANGED,
            Partners.SUBJECT,
            partner,
            mapOf("changes" to moved.map { (field, value) -> field.name to mapOf("before" to before[field], "after" to value) }.toMap()),
        )
    }
}
