package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.concurrently
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.ComputedFiling
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.internal.FilingCalculator
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.Issue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.LocalDate

/**
 * The yearly HIPA return (banded method). Today is 2026-12-27, so the 2026 return is computed as it
 * will be in January 2027.
 */
class HipaIT : IntegrationTest() {
    @Autowired
    lateinit var calculator: FilingCalculator

    @Autowired
    lateinit var profiles: ProfileService

    private val january = LocalDate.parse("2027-01-10")

    private fun saveProfile(start: String) {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json(start = start)
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun hipa2026(): ComputedFiling {
        val current = profiles.current()!!
        val period = calculator.hipaYears(current.profile, january).single { it.start.year == 2026 }
        return calculator.computeHipa(current.profile, current.version, period)
    }

    @Test
    fun `the first year needs no advance, and the return goes to the profile's municipality`() {
        saveProfile("2026-06-01")

        val filing = hipa2026()

        filing.kind shouldBe FilingKind.HIPA
        filing.periodStart shouldBe LocalDate.parse("2026-06-01")
        filing.issues.map(Issue::code) shouldNotContain "HIPA_ADVANCE_PAID_UNKNOWN"
        filing.result["form"] shouldBe "26HIPAK"
        // Deadline: 31 May of the next year (Htv. 41. § (8) a)).
        filing.deadline shouldBe LocalDate.parse("2027-05-31")
    }

    @Test
    fun `a later year waits for the advance paid, which the owner records once`() {
        saveProfile("2025-06-01")

        hipa2026().let {
            it.issues.filter { i -> i.blocking }.map(Issue::code) shouldContain "HIPA_ADVANCE_PAID_UNKNOWN"
        }

        mockMvc
            .put("/api/v1/filings/hipa-advance/2026") {
                ifMatch(mockMvc.currentETag("/api/v1/filings/hipa-advance/2026"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amountHuf":{"amount":"-1","currency":"HUF"}}"""
            }.andExpect { status { isBadRequest() } }
        mockMvc
            .put("/api/v1/filings/hipa-advance/2026") {
                ifMatch(mockMvc.currentETag("/api/v1/filings/hipa-advance/2026"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amountHuf":{"amount":"25000","currency":"HUF"}}"""
            }.andExpect { status { isOk() } }

        hipa2026().issues.map(Issue::code) shouldNotContain "HIPA_ADVANCE_PAID_UNKNOWN"
        count("audit_log", "action = 'HIPA_ADVANCE_PAID_SET' and details->>'year' = '2026'") shouldBe 1
    }

    private fun putAdvance(
        year: Int,
        amount: String,
        etag: String?,
    ) = mockMvc.put("/api/v1/filings/hipa-advance/$year") {
        etag?.let { ifMatch(it) }
        contentType = MediaType.APPLICATION_JSON
        content = """{"amountHuf":{"amount":"$amount","currency":"HUF"}}"""
    }

    private fun advanceVersion(year: Int) =
        jdbc
            .sql("select coalesce(max(version), 0) from hipa_advance_paid where year = :year")
            .param("year", year)
            .query(Int::class.java)
            .single()

    @Test
    fun `a year without an advance answers version 0, and each recording moves its ETag on`() {
        mockMvc.get("/api/v1/filings/hipa-advance/2026").andExpect {
            status { isOk() }
            header { string(HttpHeaders.ETAG, ETagSupport.toETag(0)) }
            jsonPath("$.year") { value(2026) }
            jsonPath("$.amountHuf") { value(null) }
            jsonPath("$.version") { value(0) }
        }

        putAdvance(2026, "25000", ETagSupport.toETag(0)).andExpect {
            status { isOk() }
            header { string(HttpHeaders.ETAG, ETagSupport.toETag(1)) }
            jsonPath("$.amountHuf.amount") { value("25000") }
            jsonPath("$.version") { value(1) }
        }
        putAdvance(2026, "26000", ETagSupport.toETag(1)).andExpect {
            header { string(HttpHeaders.ETAG, ETagSupport.toETag(2)) }
            jsonPath("$.version") { value(2) }
        }
        mockMvc.get("/api/v1/filings/hipa-advance/2026").andExpect { jsonPath("$.amountHuf.amount") { value("26000") } }
    }

    @Test
    fun `an advance written from a stale or no ETag is refused and changes nothing`() {
        putAdvance(2026, "25000", ETagSupport.toETag(0)).andExpect { status { isOk() } }

        // A page that still showed "nothing recorded" cannot overwrite the recording.
        putAdvance(2026, "99000", ETagSupport.toETag(0)).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }
        putAdvance(2026, "99000", etag = null).andExpect {
            status { isEqualTo(428) }
            jsonPath("$.code") { value("web.etag.if_match_required") }
        }

        mockMvc.get("/api/v1/filings/hipa-advance/2026").andExpect {
            jsonPath("$.amountHuf.amount") { value("25000") }
            jsonPath("$.version") { value(1) }
        }
        count("audit_log", "action = 'HIPA_ADVANCE_PAID_SET'") shouldBe 1
    }

    @Test
    fun `two first recordings of a year's advance, one is stored and the other is a conflict`() {
        val nothingRecorded = ETagSupport.toETag(0)

        val responses =
            concurrently(
                { putAdvance(2026, "25000", nothingRecorded).andReturn().response },
                { putAdvance(2026, "30000", nothingRecorded).andReturn().response },
            )

        responses.map { it.status } shouldContainExactly listOf(200, 409)
        responses.last().contentAsString.contains("web.etag.version_mismatch") shouldBe true
        advanceVersion(2026) shouldBe 1
        count("audit_log", "action = 'HIPA_ADVANCE_PAID_SET'") shouldBe 1
    }
}
