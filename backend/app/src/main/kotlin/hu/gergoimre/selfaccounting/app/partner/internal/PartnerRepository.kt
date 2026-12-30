package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerKind
import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerLookup
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.inUtc
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.PartnerRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_ADDRESS
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_DECISION
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_IDENTIFIER
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_MERGE_REFUSAL
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentifier
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.UpdateSetMoreStep
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** A `partner` row. */
data class PartnerRow(
    val id: PartnerId,
    val displayName: String,
    val nameKey: String,
    val nameSource: DataSource,
    val nameAsOf: LocalDate?,
    val kind: PartnerKind,
    val country: String?,
    val address: PostalAddress?,
    val addressSource: DataSource?,
    val addressAsOf: LocalDate?,
    val note: String?,
    val provisional: Boolean,
    val mergedInto: PartnerId?,
    val taxpayerLookup: TaxpayerLookup?,
    val taxpayerCheckedAt: OffsetDateTime?,
    val version: Int,
)

/** A `partner_identifier` row. */
data class IdentifierRow(
    val id: UUID,
    val partnerId: PartnerId,
    val identifier: PartnerIdentifier,
    val origin: DataSource,
    val firstSeen: LocalDate?,
    val lastSeen: LocalDate?,
)

/** A `partner_decision` row. */
data class DecisionRow(
    val partnerId: PartnerId,
    val field: DecisionField,
    val value: String,
    val note: String?,
    val decidedBy: String,
    val decidedAt: OffsetDateTime,
)

/** The fields the owner edits on the partner page. */
data class OwnerFields(
    val displayName: String,
    val nameKey: String,
    val nameSource: DataSource,
    val kind: PartnerKind,
    val country: String?,
    val note: String?,
)

/** What a new partner starts with. */
data class NewPartner(
    val displayName: String,
    val nameKey: String,
    val nameSource: DataSource,
    val nameAsOf: LocalDate?,
    val kind: PartnerKind,
    val country: String?,
    val provisional: Boolean,
    /** A Hungarian tax number to look up at NAV. */
    val lookUpTaxpayer: Boolean,
)

/** The `partner` rows: who a partner is and how the owner and the sources named it. */
@Repository
class PartnerRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun insert(p: NewPartner): PartnerId {
        val id = Ids.newId(clock)
        val now = clock.instant().utc()
        dsl
            .insertInto(PARTNER)
            .set(PARTNER.ID, id)
            .set(PARTNER.DISPLAY_NAME, p.displayName)
            .set(PARTNER.NAME_KEY, p.nameKey)
            .set(PARTNER.NAME_SOURCE, p.nameSource.name)
            .set(PARTNER.NAME_AS_OF, p.nameAsOf)
            .set(PARTNER.KIND, p.kind.name)
            .set(PARTNER.COUNTRY, p.country)
            .set(PARTNER.PROVISIONAL, p.provisional)
            .set(PARTNER.TAXPAYER_LOOKUP, if (p.lookUpTaxpayer) TaxpayerLookup.PENDING.name else null)
            .set(PARTNER.NEXT_ATTEMPT_AT, if (p.lookUpTaxpayer) now else null)
            .set(PARTNER.CREATED_AT, now)
            .set(PARTNER.UPDATED_AT, now)
            .execute()
        return PartnerId(id)
    }

    fun find(id: PartnerId): PartnerRow? = dsl.selectFrom(PARTNER).where(PARTNER.ID.eq(id.value)).fetchOne(::row)

    /** The row locked until the transaction ends, so two changes of one partner happen one after the other. */
    fun lock(id: PartnerId): PartnerRow? =
        dsl
            .selectFrom(PARTNER)
            .where(PARTNER.ID.eq(id.value))
            .forUpdate()
            .fetchOne(::row)

    fun findAll(ids: Collection<PartnerId>): List<PartnerRow> =
        if (ids.isEmpty()) emptyList() else dsl.selectFrom(PARTNER).where(PARTNER.ID.`in`(ids.map { it.value })).fetch(::row)

    /** Every partner not merged into another, by name. */
    fun live(): List<PartnerRow> =
        dsl
            .selectFrom(PARTNER)
            .where(PARTNER.MERGED_INTO.isNull)
            .orderBy(PARTNER.NAME_KEY, PARTNER.ID)
            .fetch(::row)

    /** The system partner of private customers NAV does not name. */
    fun privatePersons(): PartnerId? =
        dsl
            .select(PARTNER.ID)
            .from(PARTNER)
            .where(PARTNER.KIND.eq(PartnerKind.PRIVATE_PERSON.name).and(PARTNER.MERGED_INTO.isNull))
            .fetchOne(PARTNER.ID)
            ?.let(::PartnerId)

    /**
     * One page of the live partners in name order after ([afterKey], [afterId]): matching [query] by
     * name (prefix or contained, accents folded) or by an identifier's normal form, of [kind] (else
     * any but own accounts), among [only] when given.
     */
    fun page(
        query: QueryKeys?,
        kind: PartnerKind?,
        only: Set<PartnerId>?,
        afterKey: String?,
        afterId: UUID?,
        limit: Int,
    ): List<PartnerRow> {
        val conditions =
            listOfNotNull(
                PARTNER.MERGED_INTO.isNull,
                kind?.let { PARTNER.KIND.eq(it.name) } ?: PARTNER.KIND.ne(PartnerKind.OWN_ACCOUNT.name),
                only?.let { ids -> PARTNER.ID.`in`(ids.map { it.value }) },
                query?.let(::matching),
                afterKey?.let { key ->
                    PARTNER.NAME_KEY.gt(key).or(PARTNER.NAME_KEY.eq(key).and(PARTNER.ID.gt(checkNotNull(afterId) { "no id with the key" })))
                },
            )
        return dsl
            .selectFrom(PARTNER)
            .where(conditions)
            .orderBy(PARTNER.NAME_KEY, PARTNER.ID)
            .limit(limit)
            .fetch(::row)
    }

    private fun matching(query: QueryKeys): Condition {
        val byIdentifier =
            DSL.exists(
                DSL
                    .selectOne()
                    .from(PARTNER_IDENTIFIER)
                    .where(
                        PARTNER_IDENTIFIER.PARTNER_ID.eq(PARTNER.ID).and(
                            DSL.or(
                                listOfNotNull(
                                    query.name?.let { PARTNER_IDENTIFIER.NORMALISED.contains(it) },
                                    query.compact?.let { PARTNER_IDENTIFIER.NORMALISED.contains(it) },
                                ),
                            ),
                        ),
                    ),
            )
        return DSL.or(listOfNotNull(query.name?.let { PARTNER.NAME_KEY.contains(it) }, byIdentifier))
    }

    fun setName(
        id: PartnerId,
        displayName: String,
        nameKey: String,
        source: DataSource,
        asOf: LocalDate?,
    ) = update(id) {
        it
            .set(PARTNER.DISPLAY_NAME, displayName)
            .set(PARTNER.NAME_KEY, nameKey)
            .set(PARTNER.NAME_SOURCE, source.name)
            .set(PARTNER.NAME_AS_OF, asOf)
    }

    /** The owner's own edit of the display fields, only while the row is at [expectedVersion]; false when another write came first. */
    fun patch(
        id: PartnerId,
        expectedVersion: Int,
        fields: OwnerFields,
    ): Boolean =
        dsl
            .update(PARTNER)
            .set(PARTNER.DISPLAY_NAME, fields.displayName)
            .set(PARTNER.NAME_KEY, fields.nameKey)
            .set(PARTNER.NAME_SOURCE, fields.nameSource.name)
            .set(PARTNER.KIND, fields.kind.name)
            .set(PARTNER.COUNTRY, fields.country)
            .set(PARTNER.NOTE, fields.note)
            // The owner looked at it: it is no longer a reading nobody confirmed.
            .set(PARTNER.PROVISIONAL, false)
            .set(PARTNER.UPDATED_AT, clock.instant().utc())
            .set(PARTNER.VERSION, PARTNER.VERSION.plus(1))
            .where(PARTNER.ID.eq(id.value).and(PARTNER.VERSION.eq(expectedVersion)))
            .execute() == 1

    /** Increments the version only while the row is at [expectedVersion]; false when another write came first. */
    fun bumpVersionAt(
        id: PartnerId,
        expectedVersion: Int,
    ): Boolean =
        dsl
            .update(PARTNER)
            .set(PARTNER.UPDATED_AT, clock.instant().utc())
            .set(PARTNER.VERSION, PARTNER.VERSION.plus(1))
            .where(PARTNER.ID.eq(id.value).and(PARTNER.VERSION.eq(expectedVersion)))
            .execute() == 1

    /** Increments the version: something the owner can see changed. */
    fun bumpVersion(id: PartnerId) = update(id) { it }

    fun confirm(id: PartnerId) {
        dsl
            .update(PARTNER)
            .set(PARTNER.PROVISIONAL, false)
            .set(PARTNER.UPDATED_AT, clock.instant().utc())
            .set(PARTNER.VERSION, PARTNER.VERSION.plus(1))
            .where(PARTNER.ID.eq(id.value).and(PARTNER.PROVISIONAL.isTrue))
            .execute()
    }

    fun setNote(
        id: PartnerId,
        note: String?,
    ) = update(id) { it.set(PARTNER.NOTE, note) }

    fun setCountryIfMissing(
        id: PartnerId,
        country: String,
    ) {
        dsl
            .update(PARTNER)
            .set(PARTNER.COUNTRY, country)
            .where(PARTNER.ID.eq(id.value).and(PARTNER.COUNTRY.isNull))
            .execute()
    }

    fun setProvisional(
        id: PartnerId,
        provisional: Boolean,
    ) = update(id) { it.set(PARTNER.PROVISIONAL, provisional) }

    /** Applies [change] to the row and grows its version: something the owner can see changed. */
    fun update(
        id: PartnerId,
        change: (org.jooq.UpdateSetMoreStep<PartnerRecord>) -> org.jooq.UpdateSetMoreStep<PartnerRecord>,
    ) {
        change(dsl.update(PARTNER).set(PARTNER.UPDATED_AT, clock.instant().utc()))
            .set(PARTNER.VERSION, PARTNER.VERSION.plus(1))
            .where(PARTNER.ID.eq(id.value))
            .execute()
    }

    /** Deletes a partner with everything it holds; only for one nothing refers to any more. */
    fun delete(id: PartnerId) {
        dsl.deleteFrom(PARTNER_IDENTIFIER).where(PARTNER_IDENTIFIER.PARTNER_ID.eq(id.value)).execute()
        dsl.deleteFrom(PARTNER_DECISION).where(PARTNER_DECISION.PARTNER_ID.eq(id.value)).execute()
        dsl.deleteFrom(PARTNER_ADDRESS).where(PARTNER_ADDRESS.PARTNER_ID.eq(id.value)).execute()
        dsl
            .deleteFrom(PARTNER_MERGE_REFUSAL)
            .where(PARTNER_MERGE_REFUSAL.PARTNER_A.eq(id.value).or(PARTNER_MERGE_REFUSAL.PARTNER_B.eq(id.value)))
            .execute()
        dsl.deleteFrom(PARTNER).where(PARTNER.ID.eq(id.value)).execute()
    }

    private fun row(r: PartnerRecord) =
        PartnerRow(
            id = PartnerId(r.id),
            displayName = r.displayName,
            nameKey = r.nameKey,
            nameSource = DataSource.valueOf(r.nameSource),
            nameAsOf = r.nameAsOf,
            kind = PartnerKind.valueOf(checkNotNull(r.kind) { "partner.kind is null" }),
            country = r.country,
            address = r.address?.let { json.read(it.data(), PostalAddress::class.java) },
            addressSource = r.addressSource?.let(DataSource::valueOf),
            addressAsOf = r.addressAsOf,
            note = r.note,
            provisional = checkNotNull(r.provisional) { "partner.provisional is null" },
            mergedInto = r.mergedInto?.let(::PartnerId),
            taxpayerLookup = r.taxpayerLookup?.let(TaxpayerLookup::valueOf),
            taxpayerCheckedAt = r.taxpayerCheckedAt?.inUtc(),
            version = checkNotNull(r.version) { "partner.version is null" },
        )
}

/** A search text in the forms partners are stored in: a name key, and the letters and digits of an identifier. */
data class QueryKeys(
    val name: String?,
    val compact: String?,
)
