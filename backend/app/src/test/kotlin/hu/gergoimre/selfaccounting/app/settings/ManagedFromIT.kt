package hu.gergoimre.selfaccounting.app.settings

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.calendar.api.ObligationService
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.profile.profileETag
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.app.settings.api.Settings
import hu.gergoimre.selfaccounting.app.settings.internal.ManagedFromStartup
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import hu.gergoimre.selfaccounting.core.calendar.ObligationKind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.LocalDate

class ManagedFromIT : IntegrationTest() {
    @Autowired lateinit var filings: FilingService

    @Autowired lateinit var repo: Filings

    @Autowired lateinit var obligations: ObligationService

    @Autowired lateinit var profiles: ProfileService

    @Autowired lateinit var signals: SignalService

    @Autowired lateinit var startup: ManagedFromStartup

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun unset() = jdbc.sql("update settings set managed_from = null").update()

    private fun settings(body: String) =
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.also { settle() }

    private fun vatStates(): Map<String, FilingState> =
        filings.list(FilingKind.VAT_RETURN, includeSuperseded = false).associate { it.periodStart.toString() to it.state }

    @Test
    fun `until it is set nothing is prepared and one critical alert asks for it`() {
        unset()
        ownerJdbc.sql("truncate table filing, alert cascade").update()

        val first = filings.refreshAll()
        filings.refreshAll()

        first.computed shouldBe 0
        first.note?.key shouldBe "sync.managedFromMissing"
        count("filing") shouldBe 0
        count("alert", "code = 'MANAGED_FROM_MISSING' and severity = 'CRITICAL' and acked_at is null") shouldBe 1
        mockMvc.get("/api/v1/settings").andExpect {
            jsonPath("$.managedFrom") { value(null) }
            jsonPath("$.managedFromSource") { value("NONE") }
        }
    }

    @Test
    fun `setting it turns the earlier periods into the accountant's, closes their alerts and keeps the later ones as tasks`() {
        // Before the setting existed every finished month was a task.
        vatStates().values.toSet() shouldBe setOf(FilingState.AWAITING_APPROVAL)
        unset()
        filings.refreshAll()

        settings("""{"language":"hu","managedFrom":"2026-10-01"}""").andExpect {
            status { isOk() }
            jsonPath("$.managedFrom") { value("2026-10-01") }
            jsonPath("$.managedFromSource") { value("SETTINGS") }
        }

        val states = vatStates()
        listOf("2026-06-01", "2026-07-01", "2026-08-01", "2026-09-01").forEach { states[it] shouldBe FilingState.EXTERNAL }
        // October's row 82 is September's row 86, filed by the accountant: unknown until entered.
        states["2026-10-01"] shouldBe FilingState.BLOCKED
        repo
            .versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-10-01"))
            .first()
            .issues
            .map { it.key } shouldContain
            "CARRY_FORWARD_UNKNOWN.external"
        // The 2658 quarters before October are the accountant's too; Q4 has not ended.
        filings.list(FilingKind.CONTRIBUTIONS_2658, includeSuperseded = false).map { it.state }.toSet() shouldBe setOf(FilingState.EXTERNAL)
        count("alert", "code = 'MANAGED_FROM_MISSING' and acked_at is null") shouldBe 0
        count("audit_log", "action = 'SETTINGS_CHANGE'") shouldBe 2
    }

    @Test
    fun `the log says a return replaced in the accountant's months is kept only to compare, not that it changed outside the app`() {
        settings("""{"language":"en","managedFrom":"2026-10-01"}""").andExpect { status { isOk() } }

        for ((language, expected) in listOf(
            "en" to "This period is the accountant's: the new version is kept only to compare with their return.",
            "hu" to "Ezt az időszakot a könyvelő küldte be: az új változat csak az ő bevallásával való összevetésre szolgál.",
        )) {
            val body =
                mockMvc
                    .get("/api/v1/audit-log") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                    .andReturn()
                    .response
                    .getContentAsString(Charsets.UTF_8)
            val lines = JsonPath.read<List<String>>(body, "$.items[?(@.action == 'FILING_SUPERSEDED')].detailLines[*].text.message")
            lines shouldContain expected
            lines.none { it.contains("outside the app") || it.contains("alkalmazáson kívül") } shouldBe true
        }
    }

    @Test
    fun `the accountant's last row 86 is carried into the first period the app files`() {
        settings("""{"language":"hu","managedFrom":"2026-10-01","openingVatCarryForward":12}""").andExpect {
            status { isOk() }
            jsonPath("$.openingVatCarryForward") { value(12) }
        }

        val october = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-10-01")).first()
        october.state shouldBe FilingState.AWAITING_APPROVAL
        october.issues.map { it.code }.contains("CARRY_FORWARD_UNKNOWN") shouldBe false
        ((october.result["vat"] as Map<*, *>)["carryForward"]).toString().toBigDecimal().compareTo(12.toBigDecimal()) shouldBe 0
    }

    @Test
    fun `the accountant's periods are done and never overdue, so no deadline alert is raised for them`() {
        fun overdueNovemberVat() =
            signals.signals().filter {
                it.key.startsWith("DEADLINE_OVERDUE") &&
                    it.dedupeKey.contains("VAT_RETURN:2026-11-01")
            }
        // With every period the app's, November's unfiled VAT return (due 2026-12-21) is overdue.
        overdueNovemberVat().size shouldBe 1

        settings("""{"language":"hu","managedFrom":"2026-12-01"}""").andExpect { status { isOk() } }

        overdueNovemberVat().shouldBeEmpty()
        val profile = profiles.current()!!.profile
        val vat =
            obligations
                .between(profile, LocalDate.parse("2026-06-01"), LocalDate.parse("2027-02-28"))
                .obligations
                .filter { it.obligation.kind == ObligationKind.VAT_RETURN }
        vat
            .filter {
                it.obligation.period.start
                    .isBefore(LocalDate.parse("2026-12-01"))
            }.all { it.done && it.doneReason?.key == "obligation.done.external" } shouldBe true
        vat.single { it.obligation.period.start == LocalDate.parse("2026-12-01") }.done shouldBe false
    }

    @Test
    fun `moving it earlier makes the accountant's periods the app's tasks again`() {
        settings("""{"language":"hu","managedFrom":"2026-10-01","openingVatCarryForward":0}""").andExpect { status { isOk() } }

        settings("""{"language":"hu","managedFrom":"2026-09-01"}""").andExpect { status { isOk() } }

        val states = vatStates()
        states["2026-08-01"] shouldBe FilingState.EXTERNAL
        // The row 86 entered was September's; August's is not known.
        states["2026-09-01"] shouldBe FilingState.BLOCKED
        mockMvc.get("/api/v1/settings").andExpect { jsonPath("$.openingVatCarryForward") { value(null) } }

        settings("""{"language":"hu","openingVatCarryForward":0}""").andExpect { status { isOk() } }

        vatStates().filterKeys { it >= "2026-09-01" }.values.toSet() shouldBe setOf(FilingState.AWAITING_APPROVAL)
    }

    @Test
    fun `it must be the first day of a month, and a negative row 86 is refused`() {
        settings("""{"language":"hu","managedFrom":"2027-01-15"}""").andExpect { status { isBadRequest() } }
        settings("""{"language":"hu","openingVatCarryForward":-3}""").andExpect { status { isBadRequest() } }

        mockMvc.get("/api/v1/settings").andExpect { jsonPath("$.managedFrom") { value("2020-01-01") } }
    }

    @Test
    fun `a return is the accountant's only when its period ends before the date, so a quarter or year running across it is the app's`() {
        settings("""{"language":"hu","managedFrom":"2026-08-01"}""").andExpect { status { isOk() } }

        vatStates()["2026-07-01"] shouldBe FilingState.EXTERNAL
        val quarters =
            filings.list(FilingKind.CONTRIBUTIONS_2658, includeSuperseded = false).associate {
                it.periodEnd.toString() to
                    it.state
            }
        quarters["2026-06-30"] shouldBe FilingState.EXTERNAL
        // Q3 started before August but ends after it: the app files it.
        quarters["2026-09-30"] shouldNotBe FilingState.EXTERNAL
        val annual =
            obligations
                .between(profiles.current()!!.profile, LocalDate.parse("2027-01-01"), LocalDate.parse("2027-06-30"))
                .obligations
                .filter {
                    it.obligation.kind in setOf(ObligationKind.LOCAL_BUSINESS_TAX_RETURN, ObligationKind.ANNUAL_INCOME_TAX_RETURN) &&
                        it.obligation.period.end
                            ?.year == 2026
                }
        annual.map { it.obligation.kind }.toSet() shouldBe
            setOf(ObligationKind.LOCAL_BUSINESS_TAX_RETURN, ObligationKind.ANNUAL_INCOME_TAX_RETURN)
        annual.none { it.doneReason?.key == "obligation.done.external" } shouldBe true
    }

    private fun tracked(
        kind: ObligationKind,
        from: String = "2026-12-01",
        to: String = "2027-01-31",
    ) = obligations.between(profiles.current()!!.profile, LocalDate.parse(from), LocalDate.parse(to)).obligations.filter {
        it.obligation.kind ==
            kind
    }

    @Test
    fun `before the take-over the owner still uploads the bank statement, while the accountant's return is done`() {
        settings("""{"language":"hu","managedFrom":"2027-04-01"}""").andExpect { status { isOk() } }

        val december = tracked(ObligationKind.BANK_STATEMENT_UPLOAD).single { it.obligation.period.start == LocalDate.parse("2026-12-01") }
        december.done shouldBe false
        december.doneReason.shouldBeNull()
        tracked(ObligationKind.VAT_RETURN).single { it.obligation.period.start == LocalDate.parse("2026-11-01") }.doneReason?.key shouldBe
            "obligation.done.external"
    }

    @Test
    fun `before the take-over the quarterly statement upload stays the owner's, not the accountant's`() {
        settings("""{"language":"hu","managedFrom":"2027-04-01"}""").andExpect { status { isOk() } }

        val q4 = tracked(ObligationKind.QUIET_ACCOUNT_CHECK).single { it.obligation.period.start == LocalDate.parse("2026-10-01") }
        q4.doneReason?.key shouldBe "obligation.done.noQuarterlyAccount"
    }

    @Test
    fun `the alanyi mentesség decision is the owner's, done by staying in the VAT system and open when the profile leaves it`() {
        settings("""{"language":"hu","managedFrom":"2027-04-01"}""").andExpect { status { isOk() } }

        tracked(ObligationKind.VAT_EXEMPTION_DECISION).single().doneReason?.key shouldBe "obligation.done.stayingInVatSystem"

        mockMvc
            .put("/api/v1/profile") {
                ifMatch(checkNotNull(mockMvc.profileETag()))
                contentType = MediaType.APPLICATION_JSON
                content =
                    TestProfiles.json(
                        vatStatus =
                            """[{"range":{"start":"2026-06-01","end":"2026-12-31"},"value":"STANDARD"},""" +
                                """{"range":{"start":"2027-01-01","end":null},"value":"SMALL_BUSINESS_EXEMPT"}]""",
                        reason = "Alanyi mentesség 2027-től",
                    )
            }.andExpect { status { isOk() } }
        settle()

        val decision = tracked(ObligationKind.VAT_EXEMPTION_DECISION).single()
        decision.done shouldBe false
        decision.doneReason.shouldBeNull()
    }

    @Test
    fun `a new MANAGED_FROM at start-up re-evaluates the filings like a Settings change`() {
        val august = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-08-01")).first()
        mockMvc
            .post("/api/v1/filings/${august.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${august.id}"))
            }.andExpect { status { isOk() } }
        settings("""{"language":"hu","managedFrom":"2026-10-01"}""").andExpect { status { isOk() } }
        // October waits for the accountant's row 86: a blocked task with its alert.
        val octoberTask = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-10-01")).first()
        octoberTask.state shouldBe FilingState.BLOCKED

        fun octoberAlerts() = count("alert", "code = 'FILING_BLOCKED' and acked_at is null and subject_id = '${octoberTask.id}'")
        octoberAlerts() shouldBe 1

        // The profile and the Settings change above each ran a refresh already.
        fun refreshes() = count("job_run", "job = 'filings-refresh' and trigger = 'REQUESTED' and outcome = 'SUCCEEDED'")
        val before = refreshes()

        startup.apply(LocalDate.parse("2026-11-01"))
        settle()

        val states = vatStates()
        states["2026-10-01"] shouldBe FilingState.EXTERNAL
        states["2026-08-01"] shouldBe FilingState.APPROVED
        states["2026-11-01"] shouldBe FilingState.BLOCKED
        octoberAlerts() shouldBe 0
        count("audit_log", "action = 'SETTINGS_CHANGE' and actor = '${ManagedFrom.ENV_ACTOR}'") shouldBe 1
        refreshes() shouldBe before + 1

        // The same value at the next start changes nothing.
        startup.apply(LocalDate.parse("2026-11-01"))
        settle()
        count("audit_log", "action = 'SETTINGS_CHANGE' and actor = '${ManagedFrom.ENV_ACTOR}'") shouldBe 1
        refreshes() shouldBe before + 1
    }

    @Test
    fun `an EXTERNAL filing cannot be approved`() {
        settings("""{"language":"hu","managedFrom":"2026-10-01"}""").andExpect { status { isOk() } }
        val june = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-06-01")).first()

        mockMvc
            .post("/api/v1/filings/${june.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${june.id}"))
            }.andExpect { status { isConflict() } }
        listOf(june.state).shouldContainExactly(FilingState.EXTERNAL)
    }
}
