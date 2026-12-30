package hu.gergoimre.selfaccounting.app.operations.internal

import hu.gergoimre.platform.observability.test.MutableClock
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** What the operations log says about the browser's Content-Security-Policy reports, and how much of it. */
class CspViolationReportsTest {
    private val clock = MutableClock().apply { fixedAt(Instant.parse("2027-02-01T09:00:00Z"), ZoneId.of("Europe/Budapest")) }
    private val lines = mutableListOf<String>()
    private val reports = CspViolationReports(JsonMapper.builder().build(), clock) { lines += it }

    private fun legacy(blocked: String = "https://tracker.example.com/pixel.gif?user=secret") =
        """
        {"csp-report": {
          "document-uri": "https://accounting.example.com/documents/invoice/0190?tab=lines#top",
          "violated-directive": "img-src",
          "effective-directive": "img-src",
          "original-policy": "default-src 'self'",
          "disposition": "report",
          "blocked-uri": "$blocked",
          "source-file": "https://accounting.example.com/assets/index-abc123.js",
          "line-number": 12,
          "status-code": 200
        }}
        """.trimIndent().toByteArray()

    @Test
    fun `a report-uri report is one log line with the directive, the blocked address and where it happened, without query strings`() {
        reports.receive(CspViolationReports.CONTENT_TYPE, legacy()) shouldBe CspReportOutcome.ACCEPTED

        lines shouldHaveSize 1
        lines.single().let {
            it shouldContain "report-only"
            it shouldContain "img-src"
            it shouldContain "https://tracker.example.com/pixel.gif"
            it shouldContain "https://accounting.example.com/documents/invoice/0190"
            it shouldContain "https://accounting.example.com/assets/index-abc123.js:12"
            it shouldNotContain "secret"
            it shouldNotContain "tab=lines"
        }
    }

    @Test
    fun `a report larger than the limit is refused and logs nothing`() {
        val huge = legacy(blocked = "https://example.com/" + "a".repeat(CspViolationReports.MAX_REPORT_BYTES))

        reports.receive(CspViolationReports.CONTENT_TYPE, huge) shouldBe CspReportOutcome.TOO_LARGE
        lines.shouldBeEmpty()
    }

    @Test
    fun `a body that is not a report is refused and logs nothing`() {
        reports.receive(CspViolationReports.CONTENT_TYPE, "not json".toByteArray()) shouldBe CspReportOutcome.UNREADABLE
        reports.receive(CspViolationReports.CONTENT_TYPE, """{"something": "else"}""".toByteArray()) shouldBe
            CspReportOutcome.UNREADABLE
        reports.receive("text/plain", legacy()) shouldBe CspReportOutcome.UNREADABLE
        // The Reporting API's format: the policy names no `report-to`, so no browser sends it.
        reports.receive("application/reports+json", "[]".toByteArray()) shouldBe CspReportOutcome.UNREADABLE
        lines.shouldBeEmpty()
    }

    @Test
    fun `a long value is cut, and a line break in it cannot start a forged log line`() {
        val long = "https://example.com/" + "b".repeat(1_000) + "\nFAKE line"
        reports.receive(CspViolationReports.CONTENT_TYPE, legacy(blocked = long.replace("\n", "\\n")))

        lines.single() shouldNotContain "\n"
        lines.single().length shouldBeLessThan 1_000
        lines.single() shouldContain "…"
        lines.single() shouldNotContain "FAKE"
    }

    @Test
    fun `a flood logs at most the limit a minute, then says how many it left out, and logs again in the next minute`() {
        repeat(CspViolationReports.MAX_LINES_PER_MINUTE + 5) {
            reports.receive(CspViolationReports.CONTENT_TYPE, legacy()) shouldBe CspReportOutcome.ACCEPTED
        }
        lines shouldHaveSize CspViolationReports.MAX_LINES_PER_MINUTE

        clock.advance(Duration.ofMinutes(1))
        reports.receive(CspViolationReports.CONTENT_TYPE, legacy())

        lines.drop(CspViolationReports.MAX_LINES_PER_MINUTE).let { next ->
            next shouldHaveSize 2
            next[0] shouldContain "5 more"
            next[1] shouldContain "img-src"
        }
    }
}
