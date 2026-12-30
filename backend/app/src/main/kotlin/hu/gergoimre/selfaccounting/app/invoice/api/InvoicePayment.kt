package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate

/** How much of an invoice the payments linked to it cover. */
enum class InvoicePaymentStatus { UNPAID, PART_PAID, PAID }

/** How money paying an invoice arrived: a bank row, or cash the owner recorded. */
enum class InvoicePaidVia { BANK, CASH }

@Schema(name = "InvoiceLastPayment", description = "The latest payment counted on an invoice: how it arrived and on which day")
data class InvoiceLastPayment(
    val via: InvoicePaidVia,
    @field:Schema(description = "The bank row's booking day, or the day the cash was received") val date: LocalDate,
) {
    companion object {
        /** The latest of the [bank] and [cash] payment days; cash wins a tie. Null when there is neither. */
        fun of(
            bank: Collection<LocalDate>,
            cash: Collection<LocalDate> = emptyList(),
        ): InvoiceLastPayment? {
            val byBank = bank.maxOrNull()?.let { InvoiceLastPayment(InvoicePaidVia.BANK, it) }
            val inCash = cash.maxOrNull()?.let { InvoiceLastPayment(InvoicePaidVia.CASH, it) }
            return listOfNotNull(byBank, inCash).maxWithOrNull(compareBy({ it.date }, { it.via == InvoicePaidVia.CASH }))
        }
    }
}

@Schema(name = "InvoicePayment", description = "What the bank rows and the cash paying the invoice cover of its gross amount")
data class InvoicePayment(
    val status: InvoicePaymentStatus,
    @field:Schema(
        description =
            "The gross amount still unpaid, in the invoice's currency (zero once paid); null when a payment in another " +
                "currency pays it, since which rate converts it is not the app's to guess",
    )
    val unpaid: Money?,
    @field:Schema(description = "What bank rows pay of it, in the invoice's currency; null when a row in another currency pays it")
    val byBank: Money?,
    @field:Schema(description = "What the owner received in cash for it, in the invoice's currency")
    val inCash: Money,
    @field:Schema(description = "The latest payment counted on it; null while nothing pays it")
    val lastPayment: InvoiceLastPayment? = null,
) {
    companion object {
        /**
         * The one rule of what is unpaid: the gross amount less what the [bank] payments (each row's
         * amount, either sign) and the [cash] payments cover. Null while the invoice has no gross
         * amount or currency (a draft).
         *
         * A forint invoice with less than 1 Ft left is paid in full, with nothing unpaid: forint card
         * charges and transfers move whole forints, so the fillér of a gross like 17,536.52 is never
         * paid. The owner's decision (2026-12-29): "Paid when under 1 Ft left". Other currencies are
         * paid only when nothing is left. [lastPayment] is the latest of those payments, kept unless
         * nothing is paid.
         */
        fun of(
            invoice: Invoice,
            bank: List<Money>,
            cash: List<Money> = emptyList(),
            lastPayment: InvoiceLastPayment? = null,
        ): InvoicePayment? {
            val gross = invoice.grossAmount ?: return null
            val currency = CurrencyCode.of(invoice.currency ?: return null)
            val inCash = cash.fold(Money.zero(currency)) { sum, payment -> sum + payment }
            if (bank.any { it.currency != currency }) return InvoicePayment(InvoicePaymentStatus.PAID, null, null, inCash, lastPayment)
            val byBank = bank.fold(Money.zero(currency)) { sum, payment -> sum + payment.abs() }
            val paid = byBank + inCash
            val unpaid = Money(gross, currency) - paid
            val underOneForint = currency == CurrencyCode.HUF && unpaid.amount < BigDecimal.ONE
            return when {
                paid.isZero -> InvoicePayment(InvoicePaymentStatus.UNPAID, unpaid, byBank, inCash)
                unpaid.isPositive && !underOneForint -> InvoicePayment(InvoicePaymentStatus.PART_PAID, unpaid, byBank, inCash, lastPayment)
                else -> InvoicePayment(InvoicePaymentStatus.PAID, Money.zero(currency), byBank, inCash, lastPayment)
            }
        }
    }
}

/**
 * What pays each invoice, by [InvoicePayment.of]: for a sale, the bank credits and cash that revenue
 * counts (core's matcher); for a purchase, the bank rows linked to it. The filing module implements
 * it, as the invoice module cannot depend on the matcher's inputs.
 */
fun interface InvoicePayments {
    /** Each of [invoices] that has a gross amount and currency. */
    fun of(invoices: Collection<Invoice>): Map<InvoiceId, InvoicePayment>
}
