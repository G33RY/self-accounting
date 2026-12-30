package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_ADDRESS
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_MERGE_REFUSAL
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

/** Which partner became part of which, and the pairs the owner said are different. */
@Repository
class PartnerMergeRepository(
    private val dsl: DSLContext,
    private val partners: PartnerRepository,
    private val clock: Clock,
) {
    /** The partner [id] became part of, following merges to the end; [id] itself when it was never merged. */
    fun canonical(id: PartnerId): PartnerId? {
        var current = partners.find(id) ?: return null
        repeat(MAX_MERGE_CHAIN) {
            current = partners.find(current.mergedInto ?: return current.id) ?: return current.id
        }
        error("partner $id is merged in a chain longer than $MAX_MERGE_CHAIN")
    }

    /** Every partner merged into [id], directly or through another merged one. */
    fun absorbedInto(id: PartnerId): Set<PartnerId> {
        val found = mutableSetOf<PartnerId>()
        var frontier = setOf(id.value)
        repeat(MAX_MERGE_CHAIN) {
            val next =
                dsl
                    .select(PARTNER.ID)
                    .from(PARTNER)
                    .where(PARTNER.MERGED_INTO.`in`(frontier))
                    .fetch(PARTNER.ID)
                    .mapNotNull { it }
                    .toSet()
            if (next.isEmpty()) return found
            found += next.map(::PartnerId)
            frontier = next
        }
        error("partner $id has merges nested deeper than $MAX_MERGE_CHAIN")
    }

    fun markMerged(
        absorbed: PartnerId,
        survivor: PartnerId,
        by: String,
    ) = partners.update(absorbed) {
        it
            .set(PARTNER.MERGED_INTO, survivor.value)
            .set(PARTNER.MERGED_AT, clock.instant().utc())
            .set(PARTNER.MERGED_BY, by)
            .set(PARTNER.NEXT_ATTEMPT_AT, null as OffsetDateTime?)
    }

    fun refused(
        a: PartnerId,
        b: PartnerId,
    ): Boolean {
        val (low, high) = ordered(a, b)
        return dsl.fetchExists(PARTNER_MERGE_REFUSAL, PARTNER_MERGE_REFUSAL.PARTNER_A.eq(low).and(PARTNER_MERGE_REFUSAL.PARTNER_B.eq(high)))
    }

    fun refuse(
        a: PartnerId,
        b: PartnerId,
        by: String,
    ) {
        val (low, high) = ordered(a, b)
        dsl
            .insertInto(PARTNER_MERGE_REFUSAL)
            .set(PARTNER_MERGE_REFUSAL.PARTNER_A, low)
            .set(PARTNER_MERGE_REFUSAL.PARTNER_B, high)
            .set(PARTNER_MERGE_REFUSAL.REFUSED_BY, by)
            .set(PARTNER_MERGE_REFUSAL.REFUSED_AT, clock.instant().utc())
            .onConflictDoNothing()
            .execute()
    }

    private fun ordered(
        a: PartnerId,
        b: PartnerId,
    ): Pair<UUID, UUID> = if (a.value < b.value) a.value to b.value else b.value to a.value

    /** The absorbed partner's address history goes with its other data to the survivor. */
    fun moveAddresses(
        from: PartnerId,
        to: PartnerId,
    ) {
        dsl
            .update(PARTNER_ADDRESS)
            .set(PARTNER_ADDRESS.PARTNER_ID, to.value)
            .where(PARTNER_ADDRESS.PARTNER_ID.eq(from.value))
            .execute()
    }

    private companion object {
        const val MAX_MERGE_CHAIN = 100
    }
}
