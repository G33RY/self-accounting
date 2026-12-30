package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.AddressReading
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER_ADDRESS
import hu.gergoimre.selfaccounting.core.partner.DataSource
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate

/** A partner's current address and the addresses it was seen with. */
@Repository
class PartnerAddressRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val partners: PartnerRepository,
    private val clock: Clock,
) {
    /** Sets the current address and keeps the reading in the history. */
    fun setAddress(
        id: PartnerId,
        address: PostalAddress,
        source: DataSource,
        asOf: LocalDate?,
    ) {
        partners.update(id) {
            it
                .set(PARTNER.ADDRESS, JSONB.valueOf(json.write(address)))
                .set(PARTNER.ADDRESS_SOURCE, source.name)
                .set(PARTNER.ADDRESS_AS_OF, asOf)
        }
        addAddressReading(id, address, source, asOf)
    }

    /** Keeps an address the partner was seen with, once per address, source and date. */
    fun addAddressReading(
        id: PartnerId,
        address: PostalAddress,
        source: DataSource,
        asOf: LocalDate?,
    ) {
        val value = JSONB.valueOf(json.write(address))
        val known =
            dsl.fetchExists(
                PARTNER_ADDRESS,
                PARTNER_ADDRESS.PARTNER_ID
                    .eq(id.value)
                    .and(PARTNER_ADDRESS.ADDRESS.eq(value))
                    .and(PARTNER_ADDRESS.SOURCE.eq(source.name))
                    .and(PARTNER_ADDRESS.AS_OF.isNotDistinctFrom(asOf)),
            )
        if (known) return
        dsl
            .insertInto(PARTNER_ADDRESS)
            .set(PARTNER_ADDRESS.ID, Ids.newId(clock))
            .set(PARTNER_ADDRESS.PARTNER_ID, id.value)
            .set(PARTNER_ADDRESS.ADDRESS, value)
            .set(PARTNER_ADDRESS.SOURCE, source.name)
            .set(PARTNER_ADDRESS.AS_OF, asOf)
            .set(PARTNER_ADDRESS.CREATED_AT, clock.instant().utc())
            .execute()
    }

    fun addresses(id: PartnerId): List<AddressReading> =
        dsl
            .selectFrom(PARTNER_ADDRESS)
            .where(PARTNER_ADDRESS.PARTNER_ID.eq(id.value))
            .orderBy(PARTNER_ADDRESS.AS_OF.desc().nullsLast(), PARTNER_ADDRESS.CREATED_AT.desc())
            .fetch { r -> AddressReading(json.read(r.address.data(), PostalAddress::class.java), DataSource.valueOf(r.source), r.asOf) }
}
