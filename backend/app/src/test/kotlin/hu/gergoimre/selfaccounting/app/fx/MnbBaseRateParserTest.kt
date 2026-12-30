package hu.gergoimre.selfaccounting.app.fx

import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.fx.internal.MnbException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

/**
 * MNB's base-rate service answer (alapkamat.asmx, GetCentralBankBaseRate): the format of the service's
 * WSDL and published answers, newest first, with the rates of MNB's base-rate table
 * (https://www.mnb.hu/Jegybanki_alapkamat_alakulasa) for 2024-09 to 2026-12.
 */
class MnbBaseRateParserTest {
    private val recorded = javaClass.getResource("/mnb/get-central-bank-base-rate-2024-09-01_2026-12-30.xml")!!.readText()

    @Test
    fun `each published rate takes effect the day after its decree is published, as a fraction`() {
        val rates = MnbClient.parseBaseRates(recorded).map { it.from to it.rate.stripTrailingZeros() }

        rates shouldBe
            listOf(
                LocalDate.of(2024, 9, 25) to BigDecimal("0.065"),
                LocalDate.of(2026, 2, 25) to BigDecimal("0.0625"),
                LocalDate.of(2026, 6, 24) to BigDecimal("0.06"),
                LocalDate.of(2026, 7, 22) to BigDecimal("0.0575"),
                LocalDate.of(2026, 8, 26) to BigDecimal("0.055"),
            )
    }

    @Test
    fun `an answer without rates gives none rather than an error`() {
        val empty =
            recorded.replace(
                Regex("<GetCentralBankBaseRateResult>.*</GetCentralBankBaseRateResult>"),
                "<GetCentralBankBaseRateResult>&lt;MNBCentralBankBaseRates /&gt;</GetCentralBankBaseRateResult>",
            )

        MnbClient.parseBaseRates(empty) shouldBe emptyList()
    }

    @Test
    fun `a malformed rate or date is an error, not a zero`() {
        shouldThrow<MnbException> { MnbClient.parseBaseRates(recorded.replace("5,75", "n/a")) }
        shouldThrow<MnbException> { MnbClient.parseBaseRates(recorded.replace("2026-07-21", "21/07/2026")) }
    }

    @Test
    fun `an answer that is not the base-rate result is an error`() {
        shouldThrow<MnbException> { MnbClient.parseBaseRates(recorded.replace("GetCentralBankBaseRateResult", "SomethingElse")) }
    }
}
