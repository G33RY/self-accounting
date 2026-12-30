package hu.gergoimre.selfaccounting.app.platform.i18n

import hu.gergoimre.selfaccounting.core.money.PlainAmounts
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.Properties

/**
 * Amounts in the server's texts (alerts, problems, Telegram) read as the screens show them
 * (frontend/src/lib/format.ts): "−HUF 2,699" and "EUR 1,234.50" in English, "−2 699 Ft" and
 * "1 234,50 EUR" in Hungarian. The minus sign is U+2212; Hungarian groups with a no-break space and
 * every unit is held to its number by one.
 */
class AmountsInTextsTest {
    @Test
    fun `an alert names a forint amount and another currency the way the screens do, in both languages`() {
        val params =
            mapOf(
                "number" to "SALE-2026-014",
                "navGross" to "-2699",
                "navCurrency" to "HUF",
                "gross" to "1234.5",
                "currency" to "EUR",
            )

        assertThat(Catalog.render("alert.NAV_DIFFERS_FROM_DOCUMENT", params, Language.EN))
            .isEqualTo("Invoice SALE-2026-014 is \u2212HUF\u00A02,699 in NAV but EUR\u00A01,234.50 on the confirmed copy: check it.")
        assertThat(Catalog.render("alert.NAV_DIFFERS_FROM_DOCUMENT", params, Language.HU))
            .contains("\u22122\u00A0699\u00A0Ft")
            .contains("1\u00A0234,50\u00A0EUR")
    }

    @Test
    fun `a Telegram payable is written the way the screens write forints`() {
        val params = mapOf("amount" to "36000")

        assertThat(Catalog.render("telegram.filing.payable", params, Language.EN)).isEqualTo("Payable: HUF\u00A036,000")
        assertThat(Catalog.render("telegram.filing.payable", params, Language.HU)).isEqualTo("Fizetendő: 36\u00A0000\u00A0Ft")
    }

    @Test
    fun `a core text rendered by the app writes its forints the same way`() {
        val params = mapOf("amount" to "5000")

        assertThat(Catalog.render("obligation.payment.chamberFee", params, Language.EN)).startsWith("HUF\u00A05,000 ")
        assertThat(Catalog.render("obligation.payment.chamberFee", params, Language.HU)).startsWith("5\u00A0000\u00A0Ft ")
    }

    @Test
    fun `no app catalog entry writes a unit or a currency beside a plain amount`() {
        val offending =
            Language.entries.flatMap { language ->
                load("messages_${language.tag}.properties")
                    .filter { (_, pattern) -> PlainAmounts.found(pattern, english = language == Language.EN) }
                    .map { (key, pattern) -> "${language.tag} $key=$pattern" }
            }

        assertThat(offending).isEmpty()
    }

    private fun load(name: String): Map<String, String> {
        val stream = javaClass.classLoader.getResourceAsStream(name) ?: error("$name is not on the classpath")
        val properties = Properties().apply { stream.reader(Charsets.UTF_8).use(::load) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }
}
