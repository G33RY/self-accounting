package hu.gergoimre.selfaccounting.app.fx

import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.fx.internal.MnbException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

/**
 * MNB's base-rate service answer (alapkamat.asmx, GetCentralBankBaseRate), as the service gave it on 2026-12-31
 * for 2024-09-01 to 2026-12-30, newest first. Each rate is in force from the day the MNB decree setting it
 * takes effect, e.g. 2/2026. (II. 24.) MNB rendelet: 6,25% from 2026-02-25
 * (https://njt.jog.gov.hu/jogszabaly/2026-2-20-2C).
 */
class MnbBaseRateParserTest {
    private val recorded = javaClass.getResource("/mnb/get-central-bank-base-rate-2024-09-01_2026-12-30.xml")!!.readText()

    @Test
    fun `each rate is in force from the day MNB dates it, the day its decree takes effect, as a fraction`() {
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
        shouldThrow<MnbException> { MnbClient.parseBaseRates(recorded.replace("2026-07-22", "22/07/2026")) }
    }

    @Test
    fun `an answer that is not the base-rate result is an error`() {
        shouldThrow<MnbException> { MnbClient.parseBaseRates(recorded.replace("GetCentralBankBaseRateResult", "SomethingElse")) }
    }
}
