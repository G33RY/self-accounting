package hu.gergoimre.selfaccounting.app.fx

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.fx.api.FxRateService
import hu.gergoimre.selfaccounting.app.fx.internal.MnbException
import hu.gergoimre.selfaccounting.app.fx.internal.MnbRate
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

class FxOnDemandIT : IntegrationTest() {
    @Autowired lateinit var fx: FxRateService

    @Autowired lateinit var invoices: InvoiceService

    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    /** A EUR purchase from a cloud provider delivered on [date]. */
    private fun eurPurchase(
        number: String,
        date: String,
    ) = invoices.importFromSource(
        TestInvoices.source(
            direction = InvoiceDirection.INBOUND,
            number = number,
            issue = date,
            supplier = Triple("Example Cloud GmbH", null, "DE"),
            customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
            customerStatus = CustomerVatStatus.DOMESTIC,
            amounts = TestInvoices.Amounts(bd(100), bd(0), rate = null, currency = "EUR"),
        ),
        "test",
    )

    @Test
    fun `a missing rate a stored invoice needs is fetched from MNB right away, from a week before its date`() {
        val date = LocalDate.parse("2026-10-14")
        `when`(mnb.getExchangeRates(anyArg(), anyArg(), anyArg())).thenReturn(listOf(MnbRate(date, "EUR", 1, bd("385.12"))))
        eurPurchase("H-OCT", "2026-10-14")

        val result = fx.fillMissing()

        result.missing shouldBe 1
        result.stored shouldBe 1
        verify(mnb).getExchangeRates(LocalDate.parse("2026-10-07"), date, listOf("EUR"))
        count("fx_rate", "currency = 'EUR' and rate_date = '2026-10-14'") shouldBe 1
        // Covered now: nothing more to fetch.
        fx.hasMissing() shouldBe false
    }

    @Test
    fun `when MNB fails the gap stays, the failure is reported, and the same date is not asked again within the hour`() {
        `when`(mnb.getExchangeRates(anyArg(), anyArg(), anyArg())).thenThrow(MnbException("MNB request failed: timeout"))
        eurPurchase("H-SEP", "2026-09-16")

        val first = fx.fillMissing()
        val second = fx.fillMissing()

        first.error shouldBe "MNB request failed: timeout"
        second.missing shouldBe 0
        verify(mnb, times(1)).getExchangeRates(anyArg(), anyArg(), anyArg())
        fx.hasMissing() shouldBe true
    }

    @Test
    fun `forint items and future dates never call MNB`() {
        invoices.importFromSource(TestInvoices.purchase("H-HUF", "2026-08-05", 10_000, 2_700), "test")
        eurPurchase("H-FUTURE", "2027-03-01")

        fx.fillMissing().missing shouldBe 0
        verify(mnb, never()).getExchangeRates(anyArg(), anyArg(), anyArg())
    }
}
