package hu.gergoimre.selfaccounting.core.rules

import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class VatRatesTest {
    @Test
    fun `every rule-book year has the 5, 18 and 27 percent rates of VAT Act section 82, 27 percent being the general one`() {
        for (year in RuleBook.DEFAULT.taxYears) {
            val rates = RuleBook.DEFAULT.forYear(year).vatRates

            rates.value.rates.map { it.rate.stripTrailingZeros() } shouldBe listOf(bd("0.05"), bd("0.18"), bd("0.27"))
            rates.value.general shouldBe bd("0.27")
            rates.source shouldBe "Áfa tv. 82. § (1)–(2), 3. és 3/A. melléklet"
            rates.certainty shouldBe Certainty.CONFIRMED
        }
    }

    @Test
    fun `each rate names the 2665 rows its sales (05 to 07), domestic purchases (64 to 66) and EU goods acquisitions (12 to 14) fill`() {
        val rates =
            RuleBook.DEFAULT
                .forYear(2026)
                .vatRates.value

        rates.of(bd("0.05"))?.saleRow shouldBe "05"
        rates.of(bd("0.18"))?.saleRow shouldBe "06"
        rates.of(bd("0.27"))?.saleRow shouldBe "07"
        rates.of(bd("0.05"))?.purchaseRow shouldBe "64"
        rates.of(bd("0.18"))?.purchaseRow shouldBe "65"
        rates.of(bd("0.270"))?.purchaseRow shouldBe "66"
        rates.of(bd("0.05"))?.acquisitionRow shouldBe "12"
        rates.of(bd("0.18"))?.acquisitionRow shouldBe "13"
        rates.of(bd("0.27"))?.acquisitionRow shouldBe "14"
        rates.of(bd("0.23")) shouldBe null
        rates.isKnown(bd("0.180")) shouldBe true
        rates.isKnown(bd("0.20")) shouldBe false
    }
}
