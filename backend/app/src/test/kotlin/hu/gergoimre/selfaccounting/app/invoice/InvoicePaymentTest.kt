package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePayment
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePaymentStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** The owner's decision "Paid when under 1 Ft left": a forint invoice with less than 1 Ft unpaid is paid in full. */
class InvoicePaymentTest {
    private val huf = CurrencyCode.of("HUF")
    private val eur = CurrencyCode.of("EUR")

    /** An invented shop purchase of HUF 17,536.52. */
    private val shop = storedPurchase().copy(grossAmount = bd("17536.52"))

    private fun status(payment: InvoicePayment?) =
        payment?.status to
            payment
                ?.unpaid
                ?.amount
                ?.stripTrailingZeros()
                ?.toPlainString()

    @Test
    fun `a forint invoice paid by two card charges up to 0,52 Ft is paid in full, with nothing unpaid`() {
        status(InvoicePayment.of(shop, listOf(Money(bd("-8310"), huf), Money(bd("-9226"), huf)))) shouldBe
            (InvoicePaymentStatus.PAID to "0")
    }

    @Test
    fun `a forint invoice with 1 Ft or more left is part paid`() {
        status(InvoicePayment.of(shop, listOf(Money(bd("-17535.52"), huf)))) shouldBe (InvoicePaymentStatus.PART_PAID to "1")
    }

    @Test
    fun `a foreign-currency invoice keeps the exact rule, so 0,52 left is part paid`() {
        val euro = shop.copy(currency = "EUR")
        status(InvoicePayment.of(euro, listOf(Money(bd("17536"), eur)))) shouldBe (InvoicePaymentStatus.PART_PAID to "0.52")
    }
}
