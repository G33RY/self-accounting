package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.TaxpayerLookup
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.PARTNER
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryColumnsRepository
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryTable
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant

/** The NAV taxpayer lookup state on the partner rows. */
@Repository
class TaxpayerLookupRepository(
    private val dsl: DSLContext,
    private val partners: PartnerRepository,
    private val retries: RetryColumnsRepository,
    private val clock: Clock,
) {
    /** Asks for a NAV taxpayer lookup at the next sweep, unless one is already done or pending. */
    fun requestTaxpayerLookup(id: PartnerId) {
        dsl
            .update(PARTNER)
            .set(PARTNER.TAXPAYER_LOOKUP, TaxpayerLookup.PENDING.name)
            .set(PARTNER.NEXT_ATTEMPT_AT, clock.instant().utc())
            .where(PARTNER.ID.eq(id.value).and(PARTNER.TAXPAYER_LOOKUP.isNull))
            .execute()
    }

    /** Puts a lookup back in line for the next sweep, with fresh attempts. */
    fun requestTaxpayerLookupAgain(id: PartnerId) {
        partners.update(id) { it.set(PARTNER.TAXPAYER_LOOKUP, TaxpayerLookup.PENDING.name) }
        retries.reset(TAXPAYER_LOOKUPS, id.value, clock.instant())
    }

    fun setTaxpayerLookup(
        id: PartnerId,
        state: TaxpayerLookup,
        at: Instant,
    ) = partners.update(id) { it.set(PARTNER.TAXPAYER_LOOKUP, state.name).set(PARTNER.TAXPAYER_CHECKED_AT, at.utc()) }

    companion object {
        /** The partner rows as work items of the NAV taxpayer lookup. */
        val TAXPAYER_LOOKUPS = RetryTable(PARTNER)
    }
}
