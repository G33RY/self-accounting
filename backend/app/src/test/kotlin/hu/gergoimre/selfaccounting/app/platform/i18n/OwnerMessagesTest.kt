package hu.gergoimre.selfaccounting.app.platform.i18n

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.YearMonth

/** Telegram messages and reminders write days, months and quarters the way the web app does, in the owner's language. */
class OwnerMessagesTest {
    private fun messages(language: Language) =
        Messages(
            object : OwnerLanguageStore {
                override fun ownerLanguage() = language.tag

                override fun setOwnerLanguage(tag: String) = Unit
            },
        )

    private val en = messages(Language.EN)
    private val hu = messages(Language.HU)

    @Test
    fun `a day reads 20 December 2026 in English and 2026 december 20 in Hungarian`() {
        en.forOwner("telegram.filing.deadline", "date" to LocalDate.of(2026, 12, 20)) shouldBe "Deadline: 20 December 2026"
        hu.forOwner("telegram.filing.deadline", "date" to LocalDate.of(2026, 12, 20)) shouldBe "Határidő: 2026. december 20."
    }

    @Test
    fun `a return names its kind and its days, never a code or an ISO date`() {
        val params = arrayOf("kind" to "VAT_RETURN", "periodStart" to LocalDate.of(2026, 11, 1), "periodEnd" to LocalDate.of(2026, 11, 30))
        en.forOwner("telegram.filing.approved", *params) shouldBe "Approved: VAT return 1 November 2026 – 30 November 2026"
        hu.forOwner("telegram.filing.approved", *params) shouldBe "Jóváhagyva: ÁFA-bevallás, 2026. november 1. – 2026. november 30."
    }

    @Test
    fun `a month reads November 2026, and a quarter Q4 2026 or 2026 IV negyedév`() {
        en.forOwner("telegram.reminder.statementUpload", "account" to "Example Bank", "month" to YearMonth.of(2026, 11)) shouldBe
            "Upload the Example Bank statement for November 2026 (CSV)."
        hu.forOwner("telegram.reminder.statementUpload", "account" to "Example Bank", "month" to YearMonth.of(2026, 11)) shouldBe
            "Töltsd fel a(z) Example Bank 2026. november havi kivonatát (CSV)."
        val quarter = "2026-10-01..2026-12-31"
        en.forOwner("telegram.reminder.quarterlyStatementUpload", "account" to "Example Bank", "quarter" to quarter) shouldBe
            "Upload the Q4 2026 export of Example Bank"
        hu.forOwner("telegram.reminder.quarterlyStatementUpload", "account" to "Example Bank", "quarter" to quarter) shouldBe
            "Töltsd fel a(z) Example Bank 2026. IV. negyedév exportját"
    }

    @Test
    fun `a period that is not a whole month, quarter or year reads as its two days, and an invoice number stays as it is`() {
        en.forOwner("telegram.invoice.read", "supplier" to "Example Kft", "number" to "SZ-2026-11") shouldBe
            "Invoice read: Example Kft, no. SZ-2026-11"
        en.forOwner("telegram.filing.deadline", "date" to "2026-11-05..2026-11-20") shouldBe
            "Deadline: 5 November 2026 – 20 November 2026"
    }
}
