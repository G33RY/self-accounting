package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.PartnerIdentifierRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_IDENTIFIER
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentifier
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Repository
import java.sql.SQLException
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** The identifiers partners are known by: tax numbers, VAT numbers and names. */
@Repository
class PartnerIdentifierRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    fun identifiers(partners: Collection<PartnerId>): List<IdentifierRow> =
        if (partners.isEmpty()) {
            emptyList()
        } else {
            dsl
                .selectFrom(PARTNER_IDENTIFIER)
                .where(PARTNER_IDENTIFIER.PARTNER_ID.`in`(partners.map { it.value }))
                .orderBy(PARTNER_IDENTIFIER.KIND, PARTNER_IDENTIFIER.FIRST_SEEN.nullsLast(), PARTNER_IDENTIFIER.ID)
                .fetch(::identifierRow)
        }

    fun allIdentifiers(): List<IdentifierRow> =
        dsl
            .select(PARTNER_IDENTIFIER.asterisk())
            .from(PARTNER_IDENTIFIER)
            .join(PARTNER)
            .on(PARTNER.ID.eq(PARTNER_IDENTIFIER.PARTNER_ID))
            .where(PARTNER.MERGED_INTO.isNull)
            .orderBy(PARTNER_IDENTIFIER.ID)
            .fetchInto(PARTNER_IDENTIFIER)
            .map(::identifierRow)

    /** The live partners holding any of [identifiers]. */
    fun holders(identifiers: Collection<PartnerIdentifier>): Set<PartnerId> =
        if (identifiers.isEmpty()) {
            emptySet()
        } else {
            dsl
                .selectDistinct(PARTNER_IDENTIFIER.PARTNER_ID)
                .from(PARTNER_IDENTIFIER)
                .join(PARTNER)
                .on(PARTNER.ID.eq(PARTNER_IDENTIFIER.PARTNER_ID))
                .where(
                    PARTNER.MERGED_INTO.isNull.and(
                        DSL.or(
                            identifiers.map {
                                PARTNER_IDENTIFIER.KIND
                                    .eq(
                                        it.kind.name,
                                    ).and(PARTNER_IDENTIFIER.NORMALISED.eq(it.normalised))
                            },
                        ),
                    ),
                ).fetch(PARTNER_IDENTIFIER.PARTNER_ID)
                .map { PartnerId(checkNotNull(it) { "partner_identifier.partner_id is null" }) }
                .toSet()
        }

    /** Adds [identifier] to the partner, or widens the dates it was seen on when it holds it already. */
    fun addIdentifier(
        partner: PartnerId,
        identifier: PartnerIdentifier,
        origin: DataSource,
        seenOn: LocalDate?,
    ) {
        val now = clock.instant().utc()
        dsl
            .insertInto(PARTNER_IDENTIFIER)
            .set(PARTNER_IDENTIFIER.ID, Ids.newId(clock))
            .set(PARTNER_IDENTIFIER.PARTNER_ID, partner.value)
            .set(PARTNER_IDENTIFIER.KIND, identifier.kind.name)
            .set(PARTNER_IDENTIFIER.VALUE, identifier.value)
            .set(PARTNER_IDENTIFIER.NORMALISED, identifier.normalised)
            .set(PARTNER_IDENTIFIER.ORIGIN, origin.name)
            .set(PARTNER_IDENTIFIER.FIRST_SEEN, seenOn)
            .set(PARTNER_IDENTIFIER.LAST_SEEN, seenOn)
            .set(PARTNER_IDENTIFIER.CREATED_AT, now)
            .set(PARTNER_IDENTIFIER.UPDATED_AT, now)
            .onConflict(PARTNER_IDENTIFIER.PARTNER_ID, PARTNER_IDENTIFIER.KIND, PARTNER_IDENTIFIER.NORMALISED)
            .doUpdate()
            .set(PARTNER_IDENTIFIER.FIRST_SEEN, DSL.least(PARTNER_IDENTIFIER.FIRST_SEEN, DSL.excluded(PARTNER_IDENTIFIER.FIRST_SEEN)))
            .set(PARTNER_IDENTIFIER.LAST_SEEN, DSL.greatest(PARTNER_IDENTIFIER.LAST_SEEN, DSL.excluded(PARTNER_IDENTIFIER.LAST_SEEN)))
            .set(PARTNER_IDENTIFIER.UPDATED_AT, now)
            .execute()
    }

    fun removeIdentifier(id: UUID) {
        dsl.deleteFrom(PARTNER_IDENTIFIER).where(PARTNER_IDENTIFIER.ID.eq(id)).execute()
    }

    /** Moves an identifier to another partner, combining the dates when that one holds it already. */
    fun moveIdentifier(
        row: IdentifierRow,
        to: PartnerId,
    ) {
        removeIdentifier(row.id)
        val now = clock.instant().utc()
        dsl
            .insertInto(PARTNER_IDENTIFIER)
            .set(PARTNER_IDENTIFIER.ID, row.id)
            .set(PARTNER_IDENTIFIER.PARTNER_ID, to.value)
            .set(PARTNER_IDENTIFIER.KIND, row.identifier.kind.name)
            .set(PARTNER_IDENTIFIER.VALUE, row.identifier.value)
            .set(PARTNER_IDENTIFIER.NORMALISED, row.identifier.normalised)
            .set(PARTNER_IDENTIFIER.ORIGIN, row.origin.name)
            .set(PARTNER_IDENTIFIER.FIRST_SEEN, row.firstSeen)
            .set(PARTNER_IDENTIFIER.LAST_SEEN, row.lastSeen)
            .set(PARTNER_IDENTIFIER.CREATED_AT, now)
            .set(PARTNER_IDENTIFIER.UPDATED_AT, now)
            .onConflict(PARTNER_IDENTIFIER.PARTNER_ID, PARTNER_IDENTIFIER.KIND, PARTNER_IDENTIFIER.NORMALISED)
            .doUpdate()
            .set(PARTNER_IDENTIFIER.FIRST_SEEN, DSL.least(PARTNER_IDENTIFIER.FIRST_SEEN, DSL.excluded(PARTNER_IDENTIFIER.FIRST_SEEN)))
            .set(PARTNER_IDENTIFIER.LAST_SEEN, DSL.greatest(PARTNER_IDENTIFIER.LAST_SEEN, DSL.excluded(PARTNER_IDENTIFIER.LAST_SEEN)))
            .set(PARTNER_IDENTIFIER.UPDATED_AT, now)
            .execute()
    }

    private fun identifierRow(r: PartnerIdentifierRecord) =
        IdentifierRow(
            id = r.id,
            partnerId = PartnerId(r.partnerId),
            identifier = PartnerIdentifier(IdentifierKind.valueOf(r.kind), r.normalised, r.value),
            origin = DataSource.valueOf(r.origin),
            firstSeen = r.firstSeen,
            lastSeen = r.lastSeen,
        )

    companion object {
        /** The unique index that lets one partner only hold a tax number or EU VAT number. */
        private const val STRONG_IDENTIFIER_INDEX = "partner_identifier_strong_uq"

        /** SQLSTATE unique_violation. */
        private const val UNIQUE_VIOLATION = "23505"

        /**
         * Whether [failure] is another partner holding the strong identifier this write tried to give:
         * a unique violation whose message names the index (Postgres quotes it in every language).
         */
        fun isStrongIdentifierTaken(failure: DuplicateKeyException): Boolean =
            generateSequence<Throwable>(failure) { it.cause }
                .filterIsInstance<SQLException>()
                .any { it.sqlState == UNIQUE_VIOLATION && it.message.orEmpty().contains("\"$STRONG_IDENTIFIER_INDEX\"") }
    }
}
