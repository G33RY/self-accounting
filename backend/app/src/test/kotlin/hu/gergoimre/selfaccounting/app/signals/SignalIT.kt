package hu.gergoimre.selfaccounting.app.signals

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.LocalDate

/** Core signals become alerts once per dedupe key; WARNING and CRITICAL also go to Telegram, INFO stays on the web. */
class SignalIT : IntegrationTest() {
    @Autowired
    lateinit var signals: SignalService

    @Autowired
    lateinit var repo: Filings

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    /** Alerts raised by the signals, without the ones the profile save itself raises. */
    private fun signalAlerts(where: String) = count("alert", "dedupe_key like 'signal:%' and $where")

    @Test
    fun `the overdue November return is critical and reaches Telegram, the reserve advice is INFO and does not`() {
        // The profile saved in the setup already ran the signals (the reserve follows it); this run adds nothing new.
        signals.raise()

        // Today is 2026-12-27; the November VAT return was due 2026-12-21 and is not submitted.
        signalAlerts(
            "code = 'DEADLINE_OVERDUE' and severity = 'CRITICAL' " +
                "and dedupe_key = 'signal:DEADLINE:VAT_RETURN:2026-11-01..2026-11-30:OVERDUE'",
        ) shouldBe
            1
        signalAlerts("code = 'RESERVE_RECOMMENDATION' and severity = 'INFO'") shouldBe 1
        // Every WARNING or CRITICAL signal alert has its Telegram notification, no INFO one does.
        count(
            "alert a",
            "a.dedupe_key like 'signal:%' and (a.severity <> 'INFO') <> exists " +
                "(select 1 from notification n where n.dedupe_key = 'alert:' || a.id)",
        ) shouldBe
            0

        signals.raise() shouldBe 0
    }

    @Test
    fun `a return submitted and paid raises no deadline alert`() {
        val november = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()
        // The profile saved in the setup already ran the signals once, before the return was filed.
        val deadlineAlerts = "dedupe_key like 'signal:DEADLINE:VAT_RETURN:2026-11-01%'"
        val before = signalAlerts(deadlineAlerts)
        mockMvc
            .post("/api/v1/filings/${november.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${november.id}"))
            }.andExpect { status { isOk() } }
        mockMvc
            .post("/api/v1/filings/${november.id}/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${november.id}"))

                contentType = MediaType.APPLICATION_JSON
                content = """{"submissionRef":"26-123"}"""
            }.andExpect { status { isOk() } }

        signals.raise()

        // A nil return has nothing to pay, so submitting it is enough.
        signalAlerts(deadlineAlerts) shouldBe before
    }

    // The owner's words: the "overdue" alert "stays after the return was filed". Close it when the cause goes.
    @Test
    fun `filing an overdue return closes its overdue alert`() {
        val november = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()
        val overdue = "dedupe_key like 'signal:DEADLINE:VAT_RETURN:2026-11-01..2026-11-30:%' and acked_at is null"
        signalAlerts(overdue) shouldBe 1

        mockMvc
            .post("/api/v1/filings/${november.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${november.id}"))
            }.andExpect { status { isOk() } }
        mockMvc
            .post("/api/v1/filings/${november.id}/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${november.id}"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"submissionRef":"26-123"}"""
            }.andExpect { status { isOk() } }
        settle()

        signalAlerts(overdue) shouldBe 0
    }

    // Found in the browser review: after "App files from" was set to December, November read "Filed by the accountant"
    // while its overdue alerts stayed open.
    @Test
    fun `setting the month the app files from past an overdue return closes its overdue alerts`() {
        // As on a new install: the month is not set yet, so no return is made, and the reminders are raised.
        jdbc.sql("update settings set managed_from = null").update()
        ownerJdbc.sql("truncate table filing, alert cascade").update()
        signals.raise()
        val overdue = "dedupe_key like 'signal:DEADLINE:%:2026-11-01..2026-11-30:OVERDUE' and acked_at is null"
        signalAlerts("dedupe_key = 'signal:DEADLINE:VAT_RETURN:2026-11-01..2026-11-30:OVERDUE' and acked_at is null") shouldBe 1

        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"language":"en","managedFrom":"2026-12-01"}"""
            }.andExpect { status { isOk() } }
        settle()

        // The accountant filed the returns before December; the app's own chores (the bank statement) stay open.
        signalAlerts("$overdue and dedupe_key not like 'signal:DEADLINE:BANK_STATEMENT_UPLOAD:%'") shouldBe 0
    }
}
