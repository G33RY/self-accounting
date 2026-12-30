package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.Language
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * The storno and modification texts read as the invoice page's storno box does: the same words for
 * the same fact, articles in place, in English and Hungarian. Invented numbers.
 */
class StornoTextsTest {
    private fun render(
        key: String,
        language: Language,
        vararg params: Pair<String, String>,
    ) = Catalog.render(key, params.toMap(), language).replace('\u00A0', ' ')

    private val mirror =
        arrayOf(
            "number" to "SZ-2026-0301-S",
            "baseNumber" to "SZ-2026-0301",
            "rate" to "27",
            "actual" to "-13499",
            "expected" to "-13500",
            "currency" to "HUF",
        )

    @Test
    fun `a storno that does not mirror its original says so in the storno box's words`() {
        render("issue.STORNO_NOT_MIRROR.VAT", Language.EN, *mirror) shouldBe
            "Storno SZ-2026-0301-S does not reverse invoice SZ-2026-0301 exactly, so it waits for your review: " +
            "on the 27% VAT lines its VAT is \u2212HUF 13,499; reversing the original gives \u2212HUF 13,500."
        render("issue.STORNO_NOT_MIRROR.VAT", Language.HU, *mirror) shouldBe
            "A(z) SZ-2026-0301-S sztornó nem fordítja vissza pontosan a(z) SZ-2026-0301 számlát, ezért az ellenőrzésedre vár: " +
            "a 27%-os áfájú sorokon az áfa \u221213 499 Ft; az eredeti ellentettje \u221213 500 Ft."
        render("issue.STORNO_NOT_MIRROR.NET", Language.EN, *mirror) shouldBe
            "Storno SZ-2026-0301-S does not reverse invoice SZ-2026-0301 exactly, so it waits for your review: " +
            "on the 27% VAT lines its net amount is \u2212HUF 13,499; reversing the original gives \u2212HUF 13,500."
        render("issue.STORNO_NOT_MIRROR.NET_HUF", Language.HU, *mirror) shouldBe
            "A(z) SZ-2026-0301-S sztornó nem fordítja vissza pontosan a(z) SZ-2026-0301 számlát, ezért az ellenőrzésedre vár: " +
            "a 27%-os áfájú sorokon a forintban számolt nettó \u221213 499 Ft; az eredeti ellentettje \u221213 500 Ft."
        render("issue.STORNO_NOT_MIRROR.VAT_HUF", Language.EN, *mirror) shouldBe
            "Storno SZ-2026-0301-S does not reverse invoice SZ-2026-0301 exactly, so it waits for your review: " +
            "on the 27% VAT lines its VAT in forints is \u2212HUF 13,499; reversing the original gives \u2212HUF 13,500."
    }

    @Test
    fun `the unsupported modification text has its article in Hungarian`() {
        render("issue.MODIFICATION_VAT_UNSUPPORTED", Language.HU, "number" to "SZ-2026-0410-M1", "baseNumber" to "SZ-2026-0410") shouldBe
            "A(z) SZ-2026-0410-M1 számla a(z) SZ-2026-0410 számlát módosítja; " +
            "a módosító számla áfahatását az app még nem vallja be. Rögzítsd kézzel a bevallásban."
    }

    @Test
    fun `the remap alert counts its invoices in words, not with a raw plural`() {
        render("alert.NAV_INVOICES_REMAPPED", Language.EN, "count" to "1") shouldBe
            "1 NAV invoice: line VAT corrected from NAV's per-rate summary"
        render("alert.NAV_INVOICES_REMAPPED", Language.EN, "count" to "3") shouldBe
            "3 NAV invoices: line VAT corrected from NAV's per-rate summary"
    }
}
