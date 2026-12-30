package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * The rows of a module above that refer to partners (invoices, bank rows). The partner module owns
 * no such rows, so it asks before it removes a provisional partner nobody uses any more.
 */
interface PartnerReferences {
    fun count(partner: PartnerId): Int
}

/**
 * Whether the owner said a partner's invoices fall due on their issue date (the partner's
 * DUE_ON_ISSUE decision); core's supply-date rule takes it as an input. Implemented by [PartnerDecisions].
 */
fun interface DueOnIssueSuppliers {
    fun dueOnIssue(partner: PartnerId): Boolean
}

/** One invoice of a partner as the analytics need it; implemented by the invoice module. */
data class PartnerInvoiceFacts(
    val id: UUID,
    val partnerId: PartnerId,
    val direction: TradeDirection,
    val issueDate: LocalDate,
    val dueDate: LocalDate?,
    /** The gross amount in the invoice's currency; null when the invoice has none. */
    val gross: Money?,
    /** Null when the invoice has no HUF amount yet (no exchange rate): never counted as zero. */
    val netHuf: Money?,
    val vatHuf: Money?,
    val grossHuf: Money?,
    val lines: List<PartnerLineFacts>,
    /** Only Claude read it so far. */
    val unverified: Boolean,
    val needsReview: Boolean,
)

data class PartnerLineFacts(
    val vatTreatment: VatTreatment?,
    val netHuf: Money?,
    val vatHuf: Money?,
    val deductibleShare: BigDecimal,
)

/** What the invoice module knows of partners' invoices (not cancelled), by issue date. */
interface PartnerInvoiceFigures {
    /** The invoices of [partners] issued in [from]..[to]. */
    fun invoices(
        partners: Set<PartnerId>,
        from: LocalDate,
        to: LocalDate,
    ): List<PartnerInvoiceFacts>

    /** Every partner's net HUF total by direction in [from]..[to], for a partner's share; null where an invoice lacks HUF. */
    fun totalNet(
        direction: TradeDirection,
        from: LocalDate,
        to: LocalDate,
    ): Money?

    /** Per partner: the directions it has invoices in, how many, and the last issue date. */
    fun overview(partners: Set<PartnerId>): Map<PartnerId, PartnerInvoiceOverview>

    /** The partners with an invoice of [direction]. */
    fun partnersTrading(direction: TradeDirection): Set<PartnerId>
}

data class PartnerInvoiceOverview(
    val roles: Set<TradeDirection>,
    val invoiceCount: Int,
    val lastInvoiceDate: LocalDate?,
)

/** A bank row of a partner. */
data class PartnerBankFlow(
    val bookedOn: LocalDate,
    val amount: Money,
    val invoiceId: UUID?,
)

/** What the bank module knows: which invoices were paid when, and the money moved with a partner. */
interface PartnerPaymentFigures {
    /** The booking date of the last bank row linked to each of [invoiceIds] that has one. */
    fun paidOn(invoiceIds: Set<UUID>): Map<UUID, LocalDate>

    /** The bank rows of [partners] booked in [from]..[to]. */
    fun flows(
        partners: Set<PartnerId>,
        from: LocalDate,
        to: LocalDate,
    ): List<PartnerBankFlow>
}

/**
 * Sales invoices that bank credits and cash together pay in full, with the day of their last cash
 * payment; implemented by the invoice module, for the analytics only.
 */
fun interface PartnerCashSettlements {
    fun settledInCashOn(invoiceIds: Set<UUID>): Map<UUID, LocalDate>
}

/** The NAV taxpayer register (queryTaxpayer); implemented by the nav module. */
interface TaxpayerRegister {
    /** False when NAV is not configured: no lookup is made. */
    val enabled: Boolean

    /** Looks up the 8-digit [torzsszam]; throws [TaxpayerLookupFailed] when NAV fails, so the lookup is retried. */
    fun lookup(torzsszam: String): TaxpayerRecord
}

/**
 * NAV did not answer a taxpayer lookup (an error, a timeout) or refused it: the lookup is tried again
 * later. [missingPermission] when NAV refused because the technical user lacks the right to query.
 */
class TaxpayerLookupFailed(
    message: String?,
    cause: Throwable,
    val missingPermission: Boolean,
) : RuntimeException(message, cause)
