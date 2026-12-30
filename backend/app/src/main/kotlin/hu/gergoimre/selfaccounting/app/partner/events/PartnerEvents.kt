package hu.gergoimre.selfaccounting.app.partner.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import java.time.Instant
import java.util.UUID

/** The owner's decisions about a partner changed (the owner, the seed, an answered question or a merge): rows are sorted again. */
data class PartnerDecisionsChanged(
    val partnerId: PartnerId,
    val fields: Set<DecisionField>,
    val actor: String,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent {
    /**
     * The change can move the partner's invoices' supply dates (core SupplyDates): the VAT returns,
     * the supply-date alert and the forint amounts follow. A function, so it is not part of the stored event.
     */
    fun movesSupplyDates(): Boolean = DecisionField.DUE_ON_ISSUE in fields
}

/** [absorbedId] became part of [survivorId]: every row linked to the absorbed partner is repointed. */
data class PartnersMerged(
    val survivorId: PartnerId,
    val absorbedId: PartnerId,
    val actor: String,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent

/** The owner split [createdId] off [sourceId]: the invoices named move to the new partner, as the owner's choice. */
data class PartnerSplitOff(
    val sourceId: PartnerId,
    val createdId: PartnerId,
    val invoiceIds: List<UUID>,
    val actor: String,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
