package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.bank.api.BankPartnerBasis
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.LinkedBankPayment
import hu.gergoimre.selfaccounting.app.partner.api.PartnerBankFlow
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BANK_TRANSACTION
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The partner columns of `bank_transaction`, written only here: a classification or the owner's
 * category never touches the link, so the owner's choice of partner survives a reclassification.
 * The counterparty a link is worked out from is named here too, for rows stored without one.
 */
@Repository
class BankPartnerRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    /**
     * Stores the link ([partner] null: nobody). The version grows when the partner changes on a row
     * linked before; the first link of an imported or backfilled row is part of its arrival.
     */
    fun set(
        id: BankTransactionId,
        partner: PartnerId?,
        basis: BankPartnerBasis?,
        linkedBy: String?,
        bumpVersion: Boolean,
    ) {
        val now = clock.instant().utc()
        val update =
            dsl
                .update(BANK_TRANSACTION)
                .set(BANK_TRANSACTION.PARTNER_ID, partner?.value)
                .set(BANK_TRANSACTION.PARTNER_LINK, basis?.name)
                .set(BANK_TRANSACTION.PARTNER_LINKED_BY, linkedBy)
                .set(BANK_TRANSACTION.PARTNER_LINKED_AT, if (partner == null) null else now)
                .set(BANK_TRANSACTION.PARTNER_RESOLVED_AT, now)
        (
            if (bumpVersion) {
                update
                    .set(
                        BANK_TRANSACTION.VERSION,
                        BANK_TRANSACTION.VERSION.plus(1),
                    ).set(BANK_TRANSACTION.UPDATED_AT, now)
            } else {
                update
            }
        ).where(BANK_TRANSACTION.ID.eq(id.value))
            .execute()
    }

    fun markResolved(id: BankTransactionId) {
        dsl
            .update(BANK_TRANSACTION)
            .set(BANK_TRANSACTION.PARTNER_RESOLVED_AT, clock.instant().utc())
            .where(BANK_TRANSACTION.ID.eq(id.value))
            .execute()
    }

    fun wasResolved(id: BankTransactionId): Boolean =
        dsl.fetchExists(BANK_TRANSACTION, BANK_TRANSACTION.ID.eq(id.value).and(BANK_TRANSACTION.PARTNER_RESOLVED_AT.isNotNull))

    /** Moves every row of [from] to [to], keeping how each was linked. */
    fun repoint(
        from: PartnerId,
        to: PartnerId,
    ): Int =
        dsl
            .update(BANK_TRANSACTION)
            .set(BANK_TRANSACTION.PARTNER_ID, to.value)
            .set(BANK_TRANSACTION.VERSION, BANK_TRANSACTION.VERSION.plus(1))
            .set(BANK_TRANSACTION.UPDATED_AT, clock.instant().utc())
            .where(BANK_TRANSACTION.PARTNER_ID.eq(from.value))
            .execute()

    /** The rows paying [invoice]. */
    fun paying(invoice: InvoiceId): List<BankTransactionId> =
        dsl
            .select(BANK_TRANSACTION.ID)
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.INVOICE_ID.eq(invoice.value))
            .fetch(BANK_TRANSACTION.ID)
            .map { BankTransactionId(checkNotNull(it) { "bank_transaction.id is null" }) }

    /** Up to [limit] rows whose link was never worked out, in id order: the backfill's cursor. */
    fun unresolved(limit: Int): List<BankTransactionId> =
        dsl
            .select(BANK_TRANSACTION.ID)
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.PARTNER_RESOLVED_AT.isNull)
            .orderBy(BANK_TRANSACTION.ID)
            .limit(limit)
            .fetch(BANK_TRANSACTION.ID)
            .map { BankTransactionId(checkNotNull(it) { "bank_transaction.id is null" }) }

    /** Rows stored without a counterparty, in id order. */
    fun withoutCounterparty(): List<BankTransactionId> =
        dsl
            .select(BANK_TRANSACTION.ID)
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.COUNTERPARTY.isNull)
            .orderBy(BANK_TRANSACTION.ID)
            .fetch(BANK_TRANSACTION.ID)
            .map { BankTransactionId(checkNotNull(it) { "bank_transaction.id is null" }) }

    /** Stores the counterparty the row's wording names, on a row stored without one. */
    fun nameCounterparty(
        id: BankTransactionId,
        counterparty: String,
    ) {
        dsl
            .update(BANK_TRANSACTION)
            .set(BANK_TRANSACTION.COUNTERPARTY, counterparty)
            .set(BANK_TRANSACTION.UPDATED_AT, clock.instant().utc())
            .set(BANK_TRANSACTION.VERSION, BANK_TRANSACTION.VERSION.plus(1))
            .where(BANK_TRANSACTION.ID.eq(id.value).and(BANK_TRANSACTION.COUNTERPARTY.isNull))
            .execute()
    }

    fun countUnresolved(): Int = dsl.fetchCount(BANK_TRANSACTION, BANK_TRANSACTION.PARTNER_RESOLVED_AT.isNull)

    fun countFor(partner: PartnerId): Int = dsl.fetchCount(BANK_TRANSACTION, BANK_TRANSACTION.PARTNER_ID.eq(partner.value))

    /** Every invoice a bank row pays. */
    fun paidInvoices(): Set<InvoiceId> =
        dsl
            .selectDistinct(BANK_TRANSACTION.INVOICE_ID)
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.INVOICE_ID.isNotNull)
            .fetch(BANK_TRANSACTION.INVOICE_ID)
            .map { InvoiceId(checkNotNull(it) { "invoice_id is null" }) }
            .toSet()

    /** The rows paying each of [invoices]: each one's amount in its own currency and its booking day. */
    fun payments(invoices: Set<InvoiceId>): Map<InvoiceId, List<LinkedBankPayment>> {
        if (invoices.isEmpty()) return emptyMap()
        return dsl
            .select(BANK_TRANSACTION.INVOICE_ID, BANK_TRANSACTION.AMOUNT, BANK_TRANSACTION.CURRENCY, BANK_TRANSACTION.BOOKED_AT)
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.INVOICE_ID.`in`(invoices.map { it.value }))
            .orderBy(BANK_TRANSACTION.BOOKED_AT, BANK_TRANSACTION.ID)
            .fetch()
            .groupBy(
                { InvoiceId(checkNotNull(it.value1()) { "invoice_id is null" }) },
                {
                    LinkedBankPayment(
                        Money(
                            checkNotNull(it.value2()) { "amount is null" },
                            CurrencyCode.of(checkNotNull(it.value3()) { "currency is null" }),
                        ),
                        checkNotNull(it.value4()) { "booked_at is null" }.toLocalDate(),
                    )
                },
            )
    }

    /** The booking day of the last row paying each of [invoices]. */
    fun paidOn(invoices: Set<UUID>): Map<UUID, LocalDate> {
        if (invoices.isEmpty()) return emptyMap()
        val day = DSL.max(BANK_TRANSACTION.BOOKED_AT).cast(SQLDataType.LOCALDATE)
        return dsl
            .select(BANK_TRANSACTION.INVOICE_ID, day)
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.INVOICE_ID.`in`(invoices))
            .groupBy(BANK_TRANSACTION.INVOICE_ID)
            .fetch()
            .associate { checkNotNull(it.value1()) { "invoice_id is null" } to checkNotNull(it.value2()) { "booked_at is null" } }
    }

    /** The rows of [partners] booked in [from]..[to]. */
    fun flows(
        partners: Set<PartnerId>,
        from: LocalDate,
        to: LocalDate,
    ): List<PartnerBankFlow> =
        if (partners.isEmpty()) {
            emptyList()
        } else {
            dsl
                .select(BANK_TRANSACTION.BOOKED_AT, BANK_TRANSACTION.AMOUNT, BANK_TRANSACTION.CURRENCY, BANK_TRANSACTION.INVOICE_ID)
                .from(BANK_TRANSACTION)
                .where(
                    BANK_TRANSACTION.PARTNER_ID
                        .`in`(partners.map { it.value })
                        .and(BANK_TRANSACTION.BOOKED_AT.ge(from.atStartOfDay()))
                        .and(BANK_TRANSACTION.BOOKED_AT.lt(to.plusDays(1).atStartOfDay())),
                ).orderBy(BANK_TRANSACTION.BOOKED_AT, BANK_TRANSACTION.ID)
                .fetch { r ->
                    PartnerBankFlow(
                        checkNotNull(r.value1()) { "booked_at is null" }.toLocalDate(),
                        Money(
                            checkNotNull(r.value2()) { "amount is null" },
                            CurrencyCode.of(checkNotNull(r.value3()) { "currency is null" }),
                        ),
                        r.value4(),
                    )
                }
        }
}
