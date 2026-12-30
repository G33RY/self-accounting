package hu.gergoimre.selfaccounting.app.settings

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.signals.internal.Reminders
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put

class OwnerLanguageIT : IntegrationTest() {
    @Autowired lateinit var reminders: Reminders

    @Autowired lateinit var invoices: InvoiceService

    private fun setLanguage(language: String) =
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"language":"$language"}"""
            }.also { settle() }

    /** An invoice only Claude has read, [daysOld] days before today (2026-12-27). */
    private fun unverifiedInvoice(daysOld: Int) {
        invoices.importFromSource(TestInvoices.purchase("HK-$daysOld", "2026-12-01", 10_000, 2_700), "test")
        jdbc
            .sql(
                "update invoice set verification = 'AI_UNVERIFIED', " +
                    "created_at = timestamptz '2026-12-27 10:00+01' - make_interval(days => :days) where invoice_number = :n",
            ).param("days", daysOld)
            .param("n", "HK-$daysOld")
            .update()
    }

    private fun reminderText() =
        jdbc.sql("select text from notification where dedupe_key like 'unverified-invoices:%'").query { rs, _ -> rs.getString(1) }.single()

    @Test
    fun `the owner's language is English until set, and only a supported one is accepted`() {
        mockMvc.get("/api/v1/settings").andExpect { jsonPath("$.language") { value("en") } }

        setLanguage("hu").andExpect {
            status { isOk() }
            jsonPath("$.language") { value("hu") }
        }
        setLanguage("de").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.settings.unknownLanguage") }
            jsonPath("$.params.language") { value("de") }
        }

        mockMvc.get("/api/v1/settings").andExpect { jsonPath("$.language") { value("hu") } }
        count("audit_log", "action = 'SETTINGS_CHANGE'") shouldBe 1
    }

    @Test
    fun `the weekly reminder lists invoices only Claude has read for over three days, once a week, with links`() {
        unverifiedInvoice(daysOld = 5)
        unverifiedInvoice(daysOld = 1)

        reminders.unverifiedInvoices() shouldBe true
        reminders.unverifiedInvoices() shouldBe false

        val text = reminderText()
        text shouldStartWith "🧾 1 invoice"
        text shouldContain "HK-5"
        text shouldContain "/documents/invoice/"
        text.contains("HK-1") shouldBe false
    }

    @Test
    fun `the reminder is written in the owner's language`() {
        setLanguage("hu").andExpect { status { isOk() } }
        unverifiedInvoice(daysOld = 4)

        reminders.unverifiedInvoices() shouldBe true

        reminderText() shouldContain "számlát Claude több mint 3 napja olvasott ki"
    }

    @Test
    fun `nothing is sent when every invoice is verified or recent`() {
        unverifiedInvoice(daysOld = 2)

        reminders.unverifiedInvoices() shouldBe false
        count("notification") shouldBe 0
    }
}
