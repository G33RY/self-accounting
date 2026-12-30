package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.PartnerDecisionRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_DECISION
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.OffsetDateTime

/** The owner's decisions about partners, one row per field. */
@Repository
class PartnerDecisionRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun decisions(partners: Collection<PartnerId>): List<DecisionRow> =
        if (partners.isEmpty()) {
            emptyList()
        } else {
            dsl
                .selectFrom(PARTNER_DECISION)
                .where(PARTNER_DECISION.PARTNER_ID.`in`(partners.map { it.value }))
                .orderBy(PARTNER_DECISION.FIELD)
                .fetch(::decisionRow)
        }

    fun allDecisions(): List<DecisionRow> =
        dsl
            .select(PARTNER_DECISION.asterisk())
            .from(PARTNER_DECISION)
            .join(PARTNER)
            .on(PARTNER.ID.eq(PARTNER_DECISION.PARTNER_ID))
            .where(PARTNER.MERGED_INTO.isNull)
            .fetchInto(PARTNER_DECISION)
            .map(::decisionRow)

    fun countDecisions(): Int = dsl.fetchCount(PARTNER_DECISION)

    fun setDecision(
        partner: PartnerId,
        field: DecisionField,
        value: String,
        note: String?,
        decidedBy: String,
        // Null is now; not a default of clock.instant().utc(): Kotlin's default-argument bridge would read the clock on the Spring proxy.
        decidedAt: OffsetDateTime? = null,
    ) {
        val now = clock.instant().utc()
        dsl
            .insertInto(PARTNER_DECISION)
            .set(PARTNER_DECISION.ID, Ids.newId(clock))
            .set(PARTNER_DECISION.PARTNER_ID, partner.value)
            .set(PARTNER_DECISION.FIELD, field.name)
            .set(PARTNER_DECISION.VALUE, value)
            .set(PARTNER_DECISION.NOTE, note)
            .set(PARTNER_DECISION.DECIDED_BY, decidedBy)
            .set(PARTNER_DECISION.DECIDED_AT, decidedAt ?: now)
            .set(PARTNER_DECISION.CREATED_AT, now)
            .set(PARTNER_DECISION.UPDATED_AT, now)
            .onConflict(PARTNER_DECISION.PARTNER_ID, PARTNER_DECISION.FIELD)
            .doUpdate()
            .set(PARTNER_DECISION.VALUE, value)
            .set(PARTNER_DECISION.NOTE, DSL.coalesce(DSL.excluded(PARTNER_DECISION.NOTE), PARTNER_DECISION.NOTE))
            .set(PARTNER_DECISION.DECIDED_BY, decidedBy)
            .set(PARTNER_DECISION.DECIDED_AT, decidedAt ?: now)
            .set(PARTNER_DECISION.UPDATED_AT, now)
            .execute()
    }

    fun clearDecision(
        partner: PartnerId,
        field: DecisionField,
    ) {
        dsl
            .deleteFrom(PARTNER_DECISION)
            .where(PARTNER_DECISION.PARTNER_ID.eq(partner.value).and(PARTNER_DECISION.FIELD.eq(field.name)))
            .execute()
    }

    /** Moves a decision row as it is (who decided, when) to another partner, replacing that one's. */
    fun moveDecision(
        row: DecisionRow,
        to: PartnerId,
    ) {
        clearDecision(row.partnerId, row.field)
        setDecision(to, row.field, row.value, row.note, row.decidedBy, row.decidedAt)
    }

    private fun decisionRow(r: PartnerDecisionRecord) =
        DecisionRow(
            partnerId = PartnerId(r.partnerId),
            field = DecisionField.valueOf(r.field),
            value = r.value,
            note = r.note,
            decidedBy = r.decidedBy,
            decidedAt = r.decidedAt.inUtc(),
        )
}
