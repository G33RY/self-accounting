package hu.gergoimre.selfaccounting.core.money

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.CurrencyMismatchException
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.SplitRemainder
import hu.gergoimre.platform.core.money.sum
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Statutory rounding: amounts payable to whole forints and the '65 main sheet to whole thousands,
 * both half up, so 0.5 Ft and 500 Ft round away from zero (2665 kitöltési útmutató; Art. 2. sz.
 * melléklet I. B) 1.).
 */
class ForintTest {
    @ParameterizedTest(name = "{0} Ft is {1} whole forints")
    @CsvSource("0.5, 1", "0.49, 0", "-0.5, -1", "-0.49, 0", "1234.5, 1235", "-1234.5, -1235")
    fun `whole forints round half up`(
        amount: String,
        expected: String,
    ) {
        Forint.of(bd(amount)).toWholeForint() shouldBe huf(expected)
    }

    @ParameterizedTest(name = "{0} Ft is {1} Ft in whole thousands")
    @CsvSource("499.5, 0", "499.99, 0", "500, 1000", "-499.5, 0", "-500, -1000", "1499, 1000", "1500, 2000")
    fun `whole thousand forints round half up at 500`(
        amount: String,
        expected: String,
    ) {
        Forint.of(bd(amount)).toWholeThousandForint() shouldBe huf(expected)
    }

    @Test
    fun `a whole-thousand figure is filed as its thousands`() {
        huf(-38_000).amountInUnitsOf(Forint.THOUSAND) shouldBe bd(-38)
    }

    @Test
    fun `forint rounding refuses an amount in another currency`() {
        shouldThrow<CurrencyMismatchException> { Money(bd("10.5"), CurrencyCode.EUR).toWholeForint() }
        shouldThrow<CurrencyMismatchException> { Money(bd(500), CurrencyCode.EUR).toWholeThousandForint() }
    }

    @Test
    fun `a split into whole forints adds up to the amount exactly`() {
        val shares = huf(100_000).split(3, 0, SplitRemainder.LAST)

        shares shouldBe listOf(huf(33_333), huf(33_333), huf(33_334))
        shares.sum(Forint.HUF) shouldBe huf(100_000)
    }
}
