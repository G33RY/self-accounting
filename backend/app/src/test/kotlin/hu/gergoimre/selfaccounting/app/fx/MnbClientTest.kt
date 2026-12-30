package hu.gergoimre.selfaccounting.app.fx

import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.fx.internal.MnbException
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.LocalDate

class MnbClientTest {
    // Recorded answer of the live MNB service for 2026-12-17..23 (EUR, USD, JPY).
    private val recorded = javaClass.getResource("/mnb/get-exchange-rates-2026-12-17_23.xml")!!.readText()

    @Test
    fun `reads the doubly encoded answer with decimal commas and the JPY unit of 100`() {
        val rates = MnbClient.parseResponse(recorded)

        rates.size shouldBe 15
        val eur = rates.single { it.date == LocalDate.parse("2026-12-23") && it.currency == "EUR" }
        eur.rate.compareTo(bd("366.98")) shouldBe 0
        eur.unit shouldBe 1
        val jpy = rates.single { it.date == LocalDate.parse("2026-12-21") && it.currency == "JPY" }
        jpy.unit shouldBe 100
        jpy.rate.compareTo(bd("211.86")) shouldBe 0
    }

    @Test
    fun `a weekend-only range gives no rates rather than an error`() {
        val empty =
            recorded.replace(
                Regex("<GetExchangeRatesResult>.*</GetExchangeRatesResult>"),
                "<GetExchangeRatesResult>&lt;MNBExchangeRates /&gt;</GetExchangeRatesResult>",
            )

        MnbClient.parseResponse(empty) shouldBe emptyList()
    }

    @Test
    fun `a malformed rate is an error, not a zero`() {
        shouldThrow<MnbException> { MnbClient.parseResponse(recorded.replace("366,98000", "n/a")) }
    }
}
