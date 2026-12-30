package hu.gergoimre.selfaccounting.app.platform.i18n

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Texts stored before the tax and the quarter became words of their own (alerts, bank rows' reasons,
 * payment matches) hold `taxType = "VAT"` and `quarter = "2026 Q4"`. They are rendered when read, so they
 * must read like texts stored today. Every figure is invented.
 */
class StoredParamsTest {
    private val payment =
        mapOf(
            "taxType" to "VAT",
            "amount" to "5000.00",
            "currency" to "HUF",
            "date" to "2026-11-18",
        )

    @Test
    fun `a payment text stored with the tax's code names the tax in the reader's language`() {
        assertThat(Catalog.render("issue.NAV_PAYMENT_UNEXPLAINED", payment, Language.HU)).startsWith("ÁFA-befizetés, ")
        assertThat(Catalog.render("issue.NAV_PAYMENT_UNEXPLAINED", payment + ("taxType" to "SZJA"), Language.EN))
            .startsWith("Personal income tax (SZJA) payment ")
    }

    @Test
    fun `a text stored with the quarter as 2026 Q4 shows it as its period`() {
        val params =
            mapOf(
                "total" to "646273",
                "unpaid" to "264558",
                "vat" to "0",
                "szja" to "0",
                "tb" to "207126",
                "szocho" to "145548",
                "quarter" to "2026 Q4",
                "hipa" to "29041",
            )

        assertThat(Catalog.render("signal.RESERVE_RECOMMENDATION.owed", params, Language.EN))
            .contains("(2026-10-01..2026-12-31)")
            .doesNotContain("2026 Q4")
    }

    @Test
    fun `a text that looks the tax up in its own words keeps them`() {
        val params = mapOf("taxType" to "SZJA", "paidOn" to "2026-11-12", "paid" to "50000", "payable" to "52000")

        assertThat(Catalog.render("shadow.difference.payment", params, Language.EN)).startsWith("Personal income tax paid on ")
    }
}
