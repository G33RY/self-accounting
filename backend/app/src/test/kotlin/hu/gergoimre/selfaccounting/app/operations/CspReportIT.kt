package hu.gergoimre.selfaccounting.app.operations

import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/**
 * The frontend's report-only Content-Security-Policy names where the browser reports a violation, and
 * that endpoint logs it. The browser sends a report with the page's own cookies (same origin), so
 * behind Cloudflare Access it carries the owner's token like any other request; it sends no
 * Idempotency-Key.
 */
@ExtendWith(OutputCaptureExtension::class)
class CspReportIT : IntegrationTest() {
    private val report =
        """
        {"csp-report": {"document-uri": "https://accounting.example.com/settings", "effective-directive": "img-src",
          "violated-directive": "img-src", "disposition": "report", "blocked-uri": "https://cdn.example.net/logo.png"}}
        """.trimIndent()

    @Test
    fun `the frontend's policy sends violations to the report endpoint`() {
        anonymous.get("/settings").andExpect {
            header { string("Content-Security-Policy-Report-Only", containsString("; report-uri /api/v1/csp-reports")) }
        }
    }

    @Test
    fun `a browser's report is taken without an Idempotency-Key and logged`(output: CapturedOutput) {
        mockMvc
            .post("/api/v1/csp-reports") {
                contentType = MediaType.parseMediaType("application/csp-report")
                header("Sec-Fetch-Site", "same-origin")
                content = report
            }.andExpect { status { isNoContent() } }

        output.out shouldContain "img-src"
        output.out shouldContain "https://cdn.example.net/logo.png"
    }

    @Test
    fun `a report over the size limit is refused with a problem that says so`() {
        val response =
            mockMvc
                .post("/api/v1/csp-reports") {
                    contentType = MediaType.parseMediaType("application/csp-report")
                    content = "{" + " ".repeat(64 * 1024) + "}"
                }.andReturn()
                .response

        response.status shouldBe 413
        response.contentAsString shouldContain "\"code\":\"error.cspReport.tooLarge\""
    }

    @Test
    fun `a body that is no report is refused with a problem that says so`() {
        val response =
            mockMvc
                .post("/api/v1/csp-reports") {
                    contentType = MediaType.parseMediaType("application/csp-report")
                    content = "{}"
                }.andReturn()
                .response

        response.status shouldBe 400
        response.contentAsString shouldContain "\"code\":\"error.cspReport.unreadable\""
    }
}
