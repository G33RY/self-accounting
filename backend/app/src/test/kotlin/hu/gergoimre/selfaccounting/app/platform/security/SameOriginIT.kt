package hu.gergoimre.selfaccounting.app.platform.security

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.util.UUID

/**
 * The CSRF defence S1 must give (docs/spring-platform-adoption.md §4.2, acceptance tests 1–6), with
 * the check on as behind Cloudflare Access and the public origin configured. A write that passes the
 * check reaches the endpoint, which answers 404 for an alert that does not exist.
 */
@TestPropertySource(properties = ["platform.security.csrf.same-origin=true", "platform.security.cors.allowed-origins=$PUBLIC_ORIGIN"])
class SameOriginIT : IntegrationTest() {
    private fun ack(headers: MockHttpServletRequestDsl.() -> Unit) =
        mockMvc
            .post("/api/v1/alerts/${UUID.randomUUID()}/ack") {
                idempotencyKey()
                headers()
            }.andReturn()
            .response

    /** Refused with a problem: by the same-origin check, or, for a foreign `Origin`, by the CORS check that runs first. */
    private fun refused(
        code: String = CROSS_SITE,
        headers: MockHttpServletRequestDsl.() -> Unit,
    ) {
        val response = ack(headers)
        response.status shouldBe 403
        MediaType.parseMediaType(response.contentType!!).isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) shouldBe true
        response.contentAsString shouldContain "\"code\":\"$code\""
    }

    private fun passed(headers: MockHttpServletRequestDsl.() -> Unit) {
        ack(headers).status shouldBe 404
    }

    @Test
    fun `1 a read is never checked`() {
        mockMvc.get("/api/v1/dashboard") { header(FETCH_SITE, "cross-site") }.andExpect { status { isOk() } }
    }

    @Test
    fun `2 with Sec-Fetch-Site only same-origin and none pass, so a sibling subdomain cannot post`() {
        passed { header(FETCH_SITE, "same-origin") }
        passed { header(FETCH_SITE, "none") }
        refused { header(FETCH_SITE, "same-site") }
        refused { header(FETCH_SITE, "cross-site") }
    }

    @Test
    fun `3 without Sec-Fetch-Site the Origin must be the configured public origin`() {
        passed { header("Origin", PUBLIC_ORIGIN) }
        passed { header("Origin", PUBLIC_ORIGIN.uppercase()) }
        refused(CORS) { header("Origin", "https://evil.example") }
        refused(CORS) { header("Origin", "null") }
        // The request's own Host is not enough: behind the tunnel that is the internal address.
        refused { header("Origin", "http://localhost") }
    }

    @Test
    fun `4 a request with neither header is not from a browser and passes`() {
        passed { }
    }

    @Test
    fun `5 the public health path and the frontend's chain are checked too`() {
        mockMvc
            .post("/api/v1/health") {
                idempotencyKey()
                header(FETCH_SITE, "cross-site")
            }.andExpect { status { isForbidden() } }
        anonymous.post("/settings") { header(FETCH_SITE, "cross-site") }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("request.cross_site_rejected") }
        }
    }

    @Test
    fun `6 a refusal is a problem with a code`() {
        refused { header(FETCH_SITE, "cross-site") }
    }

    private companion object {
        const val FETCH_SITE = "Sec-Fetch-Site"
        const val CROSS_SITE = "request.cross_site_rejected"
        const val CORS = "request.cors_rejected"
    }
}

private const val PUBLIC_ORIGIN = "https://books.example.test"
