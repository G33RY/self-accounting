package hu.gergoimre.selfaccounting.app.calendar

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.calendar.api.ObligationService
import hu.gergoimre.selfaccounting.app.calendar.api.TrackedObligation
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.calendar.ObligationKind
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.util.UUID

/** The core obligation calendar with done-tracking, as `GET /api/v1/obligations` shows it. */
class ObligationIT : IntegrationTest() {
    @Autowired
    lateinit var obligations: ObligationService

    @Autowired
    lateinit var profiles: ProfileService

    @Autowired
    lateinit var filings: FilingService

    @Autowired
    lateinit var repo: Filings

    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var questions: QuestionService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun tracked(
        kind: ObligationKind,
        start: String,
    ): TrackedObligation =
        obligations
            .between(profiles.current()!!.profile, LocalDate.parse("2026-06-01"), LocalDate.parse("2027-12-31"))
            .obligations
            .single { it.obligation.kind == kind && it.obligation.period.start == LocalDate.parse(start) }

    @Test
    fun `a VAT return is done only once its filing is submitted and paid`() {
        invoices.importFromSource(TestInvoices.sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        val invoice = jdbc.sql("select id from invoice").query(UUID::class.java).single()
        mockMvc.patch("/api/v1/invoices/$invoice") {
            ifMatch(mockMvc.currentETag("/api/v1/invoices/$invoice"))
            contentType = MediaType.APPLICATION_JSON
            content =
                """{"lines":[{"vatRate":0.27,"netAmount":120000,"vatAmount":32400,"grossAmount":152400,"vatTreatment":"DOMESTIC_SALE"}]}"""
        }
        filings.refreshAll()
        val filing = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()
        tracked(ObligationKind.VAT_RETURN, "2026-11-01").done shouldBe false

        mockMvc.post("/api/v1/filings/${filing.id}/approve") {
            idempotencyKey()
            ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))
        }
        mockMvc.post("/api/v1/filings/${filing.id}/mark-submitted") {
            idempotencyKey()
            ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))

            contentType = MediaType.APPLICATION_JSON
            content = """{"submissionRef":"26-123"}"""
        }
        tracked(ObligationKind.VAT_RETURN, "2026-11-01").done shouldBe false

        mockMvc.post("/api/v1/filings/${filing.id}/mark-paid") {
            idempotencyKey()
            ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))

            contentType = MediaType.APPLICATION_JSON
            content = """{"amountHuf":{"amount":"32400","currency":"HUF"}}"""
        }
        tracked(ObligationKind.VAT_RETURN, "2026-11-01").let {
            it.done shouldBe true
            it.doneReason!!.english shouldStartWith "submitted and paid"
            it.filing!!.id shouldBe filing.id
        }
        mockMvc
            .get("/api/v1/obligations") {
                param("from", "2026-12-01")
                param("to", "2026-12-31")
            }.andExpect {
                jsonPath("$[?(@.key == 'VAT_RETURN:2026-11-01..2026-11-30')].done") { value(true) }
            }
    }

    /** The A60 is a data return filed with the VAT return: it pays nothing, so its row shows no amount. */
    @Test
    fun `the A60 row links its VAT return but shows no amount, while the VAT return's row shows the payable`() {
        invoices.importFromSource(TestInvoices.sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        filings.refreshAll()
        val filing = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()

        mockMvc
            .get("/api/v1/obligations") {
                param("from", "2026-12-01")
                param("to", "2026-12-31")
            }.andExpect {
                jsonPath(
                    "$[?(@.key == 'VAT_RETURN:2026-11-01..2026-11-30')].payableHuf.amount",
                ) { value(filing.payableHuf!!.amount.toString()) }
                jsonPath("$[?(@.key == 'EU_RECAPITULATIVE_STATEMENT:2026-11-01..2026-11-30')].filingId") { value(filing.id.toString()) }
                jsonPath("$[?(@.key == 'EU_RECAPITULATIVE_STATEMENT:2026-11-01..2026-11-30')].payableHuf") { value(null as Any?) }
            }
    }

    @Test
    fun `an obligation the app cannot see is marked done by hand with a reason, and can be undone`() {
        val annual = tracked(ObligationKind.ANNUAL_INCOME_TAX_RETURN, "2026-06-01")
        annual.done shouldBe false

        mockMvc
            .post("/api/v1/obligations/done") {
                idempotencyKey()

                contentType = MediaType.APPLICATION_JSON
                content = """{"key":"${annual.key}"}"""
            }.andExpect { status { isBadRequest() } }
        mockMvc
            .post("/api/v1/obligations/done") {
                idempotencyKey()

                contentType = MediaType.APPLICATION_JSON
                content = """{"key":"${annual.key}","reason":"Beadva az eSZJA-ban"}"""
            }.andExpect { status { isOk() } }
        tracked(ObligationKind.ANNUAL_INCOME_TAX_RETURN, "2026-06-01").doneReason?.english shouldBe "Beadva az eSZJA-ban"
        count("audit_log", "action = 'OBLIGATION_DONE'") shouldBe 1

        mockMvc
            .post("/api/v1/obligations/undone") {
                idempotencyKey()

                contentType = MediaType.APPLICATION_JSON
                content = """{"key":"${annual.key}"}"""
            }.andExpect { status { isOk() } }
        tracked(ObligationKind.ANNUAL_INCOME_TAX_RETURN, "2026-06-01").done shouldBe false

        mockMvc
            .post("/api/v1/obligations/done") {
                idempotencyKey()

                contentType = MediaType.APPLICATION_JSON
                content = """{"key":"nonsense","reason":"x"}"""
            }.andExpect { status { isBadRequest() } }
    }

    @Test
    fun `without an account set to quarterly statements, the quarterly statement task is done`() {
        tracked(ObligationKind.QUIET_ACCOUNT_CHECK, "2026-07-01").doneReason?.english shouldBe "no account is set to quarterly statements"
    }
}
