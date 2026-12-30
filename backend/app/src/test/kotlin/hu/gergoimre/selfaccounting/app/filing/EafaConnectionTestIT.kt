package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.eafaError
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.eafaResponse
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.tag
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import io.kotest.matchers.maps.shouldContainExactly as mapShouldContainExactly

/**
 * "Test the eÁFA connection" in Settings, against a fake eÁFA M2M server: the owner sees whether the
 * login, the signing key and the address work before any return exists, in plain words, and the
 * check can never submit, prepare or change anything at NAV (owner rule O9). All data is invented.
 */
class EafaConnectionTestIT : IntegrationTest() {
    @BeforeEach
    fun start() {
        nav.reset()
    }

    @Test
    fun `a working connection says so with what NAV answered and sends NAV only the read-only list of returns`() {
        nav.on("queryDeclarationList") { eafaResponse("QueryDeclarationListResponse", ONE_RETURN) }

        val run = press()

        run.outcome shouldBe RunOutcome.SUCCEEDED
        run.message shouldContain "Connected"
        run.message shouldContain "12345676"
        run.message shouldContain "1 return"
        nav.counts() mapShouldContainExactly mapOf("queryDeclarationList" to 1)
        val request = nav.requestsFor("queryDeclarationList").single()
        // The past 35 days up to today (NAV's longest window for one query), so one request is enough.
        listOf(tag(request, "taxpointDateFrom"), tag(request, "taxpointDateTo")) shouldContainExactly listOf("2026-11-23", "2026-12-27")
    }

    @Test
    fun `the result is in Hungarian when the owner reads Hungarian`() {
        nav.on("queryDeclarationList") { eafaResponse("QueryDeclarationListResponse", "<declarationList/><statementList/>") }

        val run = press(language = "hu")

        run.message shouldContain "Kapcsolat rendben"
    }

    @Test
    fun `a wrong login says to check the login, keeps NAV's code and message and is not retried`() {
        nav.on("queryDeclarationList", status = 401) { eafaError("INVALID_SECURITY_USER", "hibás login + passwordHash pár") }

        val run = press()

        // A failed test is a failed run, so the job list does not call it a success.
        run.outcome shouldBe RunOutcome.FAILED
        run.message shouldContain "login was refused"
        run.message shouldContain "INVALID_SECURITY_USER"
        run.message shouldContain "hibás login + passwordHash pár"
        run.message shouldContain "login name, password and tax number"
        run.nextAttemptAt shouldBe null
        // The owner reads the answer on the screen: a refusal raises no alert.
        count("alert", "true") shouldBe 0
    }

    @Test
    fun `a taxpayer NAV does not know is a wrong login, although NAV sends it as HTTP 500`() {
        nav.on("queryDeclarationList", status = 500) { eafaError("NOT_REGISTERED_CUSTOMER", "a kérésben megadott adózó nem található") }

        val run = press()

        run.message shouldContain "login was refused"
        run.message shouldContain "NOT_REGISTERED_CUSTOMER"
        run.nextAttemptAt shouldBe null
    }

    @Test
    fun `a technical user without the eÁFA right is told which right to give`() {
        nav.on("queryDeclarationList", status = 403) { eafaError("FORBIDDEN", "nem jogosult") }

        val run = press()

        run.message shouldContain "FORBIDDEN"
        run.message shouldContain "VM2M Kényelmi szolgáltatások, lekérdezések"
    }

    @Test
    fun `a wrong signing key is named`() {
        nav.on("queryDeclarationList", status = 400) { eafaError("INVALID_REQUEST_SIGNATURE", "a requestSignature hibás") }

        val run = press()

        run.message shouldContain "INVALID_REQUEST_SIGNATURE"
        run.message shouldContain "Check the signing key"
    }

    @Test
    fun `NAV's gateway refusing the server's network gives the support ID for NAV's helpdesk and no raw page`() {
        nav.on("queryDeclarationList", status = 403) {
            "<html><head><title>Request Rejected</title></head><body>The requested URL was rejected. " +
                "Your support ID is: 15853867670641866984<br></body></html>"
        }

        val run = press()

        run.message shouldContain "15853867670641866984"
        run.message shouldNotContain "<"
        run.nextAttemptAt shouldBe null
    }

    @Test
    fun `an answer that is not NAV's says to check the address, without showing the raw answer`() {
        nav.on("queryDeclarationList", status = 404) { "<unexpected><secret>raw</secret></unexpected>" }

        val run = press()

        run.message shouldContain "eÁFA address"
        run.message shouldNotContain "<"
        run.message shouldNotContain "raw"
    }

    @Test
    fun `an unreachable NAV is tried again a bounded number of times, with growing waits, then given up`() {
        nav.dropConnection("queryDeclarationList")

        val first = press()

        first.outcome shouldBe RunOutcome.FAILED
        first.message shouldContain "could not reach"
        (first.nextAttemptAt != null) shouldBe true
        clock.advance(Duration.ofMinutes(1))
        tick()[JOB] shouldBe RunOutcome.FAILED
        // The second wait is twice the first.
        clock.advance(Duration.ofMinutes(1))
        tick()[JOB] shouldBe null
        clock.advance(Duration.ofMinutes(1))
        tick()[JOB] shouldBe RunOutcome.FAILED
        clock.advance(Duration.ofHours(1))
        tick()[JOB] shouldBe null
        nav.counts() mapShouldContainExactly mapOf("queryDeclarationList" to 3)
    }

    @Test
    fun `NAV's maintenance answer is tried again`() {
        nav.on("queryDeclarationList", status = 503) { eafaError("SERVICE_UNAVAILABLE", "karbantartás van folyamatban") }

        val run = press()

        run.outcome shouldBe RunOutcome.FAILED
        run.message shouldContain "SERVICE_UNAVAILABLE"
        (run.nextAttemptAt != null) shouldBe true
    }

    @Test
    fun `no secret of the technical user appears in the result, whatever NAV answers`() {
        nav.on("queryDeclarationList", status = 401) { eafaError("INVALID_SECURITY_USER") }

        val run = press()

        listOf(PASSWORD, SIGN_KEY, EXCHANGE_KEY).forEach { run.message shouldNotContain it }
    }

    @Test
    fun `each test is written in the log with its result`() {
        nav.on("queryDeclarationList", status = 403) { eafaError("FORBIDDEN", "nem jogosult") }
        press()

        mockMvc
            .get("/api/v1/audit-log")
            .andExpect {
                status { isOk() }
                jsonPath("$.items[0].actionLabel.message") { value("eÁFA connection tested") }
                jsonPath("$.items[0].detailLines[*].text.message") {
                    value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("FORBIDDEN")))
                }
            }
    }

    private class Run(
        val outcome: RunOutcome,
        val message: String,
        val nextAttemptAt: String?,
    )

    /** Presses the button (the job's run endpoint) and reads the finished run as the screen gets it. */
    private fun press(language: String = "en"): Run {
        val started =
            mockMvc.post("/api/v1/jobs/$JOB/run") {
                idempotencyKey()
                header(HttpHeaders.ACCEPT_LANGUAGE, language)
            }
        val outcome = awaitRun(started)
        val runId = Regex("\"runId\"\\s*:\\s*\"([^\"]+)\"").find(started.andReturn().response.contentAsString)!!.groupValues[1]
        val body =
            mockMvc
                .get("/api/v1/job-runs/$runId") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val run = json.read<Map<String, Any?>>(body)
        val summary = run["summary"] as? Map<*, *>
        return Run(outcome, (summary?.get("message") ?: run["error"] ?: "").toString(), run["nextAttemptAt"] as String?)
    }

    private companion object {
        const val JOB = "eafa-connection-test"
        val nav = FakeNavServer("/analyticsService/v2")

        const val PASSWORD = "invented-Password-1"
        const val SIGN_KEY = "ab-cdef-0123456789abcdef0123TEST"
        const val EXCHANGE_KEY = "0123456789ABCDEF"

        const val ONE_RETURN =
            "<declarationList><declarationListItem>" +
                "<declarationProcessingId>PROC-INVENTED-1</declarationProcessingId>" +
                "<declarationSchema>VAT_DECLARATION</declarationSchema>" +
                "<originalRequestVersion>1.0</originalRequestVersion>" +
                "</declarationListItem></declarationList><statementList/>"

        @JvmStatic
        @DynamicPropertySource
        fun fakeEafa(registry: DynamicPropertyRegistry) {
            // Invented credentials of a fictional technical user; Online Számla is never reached.
            registry.add("app.nav.base-url") { "http://127.0.0.1:9/invoiceService/v3" }
            registry.add("app.nav.login") { "testlogin01" }
            registry.add("app.nav.password") { PASSWORD }
            registry.add("app.nav.sign-key") { SIGN_KEY }
            registry.add("app.nav.exchange-key") { EXCHANGE_KEY }
            registry.add("app.nav.tax-number") { "12345676-1-42" }
            registry.add("app.nav.software-id") { TEST_SOFTWARE.softwareId }
            registry.add("app.nav.software-dev-tax-number") { TEST_SOFTWARE.softwareDevTaxNumber }
            registry.add("app.nav.eafa-base-url") { nav.baseUrl.toString() }
        }
    }
}
