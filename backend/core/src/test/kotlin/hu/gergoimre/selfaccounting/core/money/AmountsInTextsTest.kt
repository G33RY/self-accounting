package hu.gergoimre.selfaccounting.core.money

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Catalogs
import hu.gergoimre.selfaccounting.core.MessageCatalog
import hu.gergoimre.selfaccounting.core.Template
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * Amounts in owner-facing texts read the way the web app shows them (frontend/src/lib/format.ts):
 * English "HUF 36,000", "−HUF 2,699", "EUR 1,234.50"; the minus sign is U+2212 and the unit is held
 * to the number by a no-break space.
 */
class AmountsInTextsTest {
    @Test
    fun `a forint amount in a text is written as the app writes it`() {
        val template = Template("test.money.huf", "Pay {amount#huf} now")

        template.text("amount" to Forint.of(-2699)).english shouldBe "Pay \u2212HUF\u00A02,699 now"
        template.text("amount" to Forint.of(36000)).english shouldBe "Pay HUF\u00A036,000 now"
    }

    @Test
    fun `an amount in another currency is written with its currency code first, with cents`() {
        val template = Template("test.money.other", "Paid {amount#money:currency}")

        template.text("amount" to BigDecimal("1234.5"), "currency" to "EUR").english shouldBe "Paid EUR\u00A01,234.50"
        template.text("amount" to Money(BigDecimal("-1234.5"), CurrencyCode.of("EUR")), "currency" to "EUR").english shouldBe
            "Paid \u2212EUR\u00A01,234.50"
        template.text("amount" to BigDecimal("36000.00"), "currency" to "HUF").english shouldBe "Paid HUF\u00A036,000"
    }

    @Test
    fun `a figure in thousand forints is written as the app writes it`() {
        Template("test.money.thousand", "Row 22: {tax#thousandHuf}").text("tax" to 12345).english shouldBe
            "Row 22: 12,345\u00A0HUF thousand"
    }

    @Test
    fun `no catalog entry writes a unit or a currency beside a plain amount`() {
        val offending =
            listOf(MessageCatalog.ENGLISH to true, MessageCatalog.HUNGARIAN to false).flatMap { (path, english) ->
                Catalogs
                    .entries(path)
                    .filter { (_, pattern) -> PlainAmounts.found(pattern, english) }
                    .map { (key, pattern) -> "$path $key=$pattern" }
            }

        offending.shouldBeEmpty()
    }
}
