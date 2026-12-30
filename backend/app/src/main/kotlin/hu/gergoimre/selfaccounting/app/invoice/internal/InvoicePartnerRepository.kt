package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePartnerBasis
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE
import hu.gergoimre.selfaccounting.core.money.Forint
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime

/** An invoice's partner link as stored, locked for the change that reads it. */
data class StoredPartnerLink(
    val partnerId: PartnerId?,
    val basis: InvoicePartnerBasis?,
    val resolvedAt: OffsetDateTime?,
)

/**
 * The partner columns of `invoice`, written only here: a save of the invoice's other fields never
 * touches the link, so a correction cannot undo the owner's choice of partner.
 */
@Repository
class InvoicePartnerRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun lock(id: InvoiceId): StoredPartnerLink? =
        dsl
            .select(INVOICE.PARTNER_ID, INVOICE.PARTNER_LINK, INVOICE.PARTNER_RESOLVED_AT)
            .from(INVOICE)
            .where(INVOICE.ID.eq(id.value))
            .forUpdate()
            .fetchOne { (partner, link, resolved) ->
                StoredPartnerLink(partner?.let(::PartnerId), link?.let(InvoicePartnerBasis::valueOf), resolved)
            }

    /**
     * Stores the link ([partner] null: nobody) and when it was worked out. The version grows when the
     * partner changes on an invoice linked before; the first link of a new or backfilled invoice is
     * part of its arrival, not a change the owner could have seen.
     */
    fun set(
        id: InvoiceId,
        partner: PartnerId?,
        basis: InvoicePartnerBasis?,
        linkedBy: String?,
        bumpVersion: Boolean,
    ) {
        val now = clock.instant().utc()
        val update =
            dsl
                .update(INVOICE)
                .set(INVOICE.PARTNER_ID, partner?.value)
                .set(INVOICE.PARTNER_LINK, basis?.name)
                .set(INVOICE.PARTNER_LINKED_BY, linkedBy)
                .set(INVOICE.PARTNER_LINKED_AT, if (partner == null) null else now)
                .set(INVOICE.PARTNER_RESOLVED_AT, now)
        (if (bumpVersion) update.set(INVOICE.VERSION, INVOICE.VERSION.plus(1)).set(INVOICE.UPDATED_AT, now) else update)
            .where(INVOICE.ID.eq(id.value))
            .execute()
    }

    /** Records that the link was worked out and stays as it is. */
    fun markResolved(id: InvoiceId) {
        dsl
            .update(INVOICE)
            .set(INVOICE.PARTNER_RESOLVED_AT, clock.instant().utc())
            .where(INVOICE.ID.eq(id.value))
            .execute()
    }

    /** Moves every invoice of [from] to [to], keeping how each was linked; the invoices moved. */
    fun repoint(
        from: PartnerId,
        to: PartnerId,
    ): List<InvoiceId> =
        dsl
            .update(INVOICE)
            .set(INVOICE.PARTNER_ID, to.value)
            .set(INVOICE.VERSION, INVOICE.VERSION.plus(1))
            .set(INVOICE.UPDATED_AT, clock.instant().utc())
            .where(INVOICE.PARTNER_ID.eq(from.value))
            .returning(INVOICE.ID)
            .fetch(INVOICE.ID)
            .map { InvoiceId(checkNotNull(it) { "invoice.id is null" }) }

    /** Up to [limit] invoices whose link was never worked out, in id order: the backfill's cursor. */
    fun unresolved(limit: Int): List<InvoiceId> =
        dsl
            .select(INVOICE.ID)
            .from(INVOICE)
            .where(INVOICE.PARTNER_RESOLVED_AT.isNull)
            .orderBy(INVOICE.ID)
            .limit(limit)
            .fetch(INVOICE.ID)
            .map { InvoiceId(checkNotNull(it) { "invoice.id is null" }) }

    fun countUnresolved(): Int = dsl.fetchCount(INVOICE, INVOICE.PARTNER_RESOLVED_AT.isNull)

    fun countFor(partner: PartnerId): Int = dsl.fetchCount(INVOICE, INVOICE.PARTNER_ID.eq(partner.value))

    /** The invoices (not cancelled) of [partners] issued in [from]..[to]. */
    fun idsOf(
        partners: Set<PartnerId>,
        from: LocalDate,
        to: LocalDate,
    ): List<InvoiceId> =
        if (partners.isEmpty()) {
            emptyList()
        } else {
            dsl
                .select(INVOICE.ID)
                .from(INVOICE)
                .where(
                    INVOICE.PARTNER_ID
                        .`in`(partners.map { it.value })
                        .and(INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name))
                        .and(INVOICE.ISSUE_DATE.between(from, to)),
                ).orderBy(INVOICE.ISSUE_DATE, INVOICE.ID)
                .fetch(INVOICE.ID)
                .map { InvoiceId(checkNotNull(it) { "invoice.id is null" }) }
        }

    /** The net HUF of every invoice of [direction] issued in [from]..[to]; null when one has no HUF amount yet. */
    fun totalNet(
        direction: InvoiceDirection,
        from: LocalDate,
        to: LocalDate,
    ): Money? {
        val counted =
            INVOICE.DIRECTION
                .eq(direction.name)
                .and(INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name))
                .and(INVOICE.ISSUE_DATE.between(from, to))
        val row =
            dsl
                .select(DSL.sum(INVOICE.NET_HUF), DSL.count(), DSL.count(INVOICE.NET_HUF))
                .from(INVOICE)
                .where(counted)
                .fetchSingle()
        val (sum, all, converted) = row
        if (all == 0 || all != converted) return null
        return Forint.of(checkNotNull(sum) { "a sum of invoices is null" })
    }

    /** Per partner: its directions, invoice count and last issue date. */
    fun overview(partners: Set<PartnerId>): Map<PartnerId, Triple<Set<InvoiceDirection>, Int, LocalDate?>> =
        if (partners.isEmpty()) {
            emptyMap()
        } else {
            dsl
                .select(INVOICE.PARTNER_ID, INVOICE.DIRECTION, DSL.count(), DSL.max(INVOICE.ISSUE_DATE))
                .from(INVOICE)
                .where(INVOICE.PARTNER_ID.`in`(partners.map { it.value }).and(INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name)))
                .groupBy(INVOICE.PARTNER_ID, INVOICE.DIRECTION)
                .fetch()
                .groupBy { PartnerId(checkNotNull(it.value1()) { "partner_id is null" }) }
                .mapValues { (_, rows) ->
                    Triple(
                        rows.map { InvoiceDirection.valueOf(checkNotNull(it.value2()) { "direction is null" }) }.toSet(),
                        rows.sumOf { it.value3() },
                        rows.mapNotNull { it.value4() }.maxOrNull(),
                    )
                }
        }

    fun partnersTrading(direction: InvoiceDirection): Set<PartnerId> =
        dsl
            .selectDistinct(INVOICE.PARTNER_ID)
            .from(INVOICE)
            .where(INVOICE.DIRECTION.eq(direction.name).and(INVOICE.PARTNER_ID.isNotNull))
            .fetch(INVOICE.PARTNER_ID)
            .map { PartnerId(checkNotNull(it) { "partner_id is null" }) }
            .toSet()
}
