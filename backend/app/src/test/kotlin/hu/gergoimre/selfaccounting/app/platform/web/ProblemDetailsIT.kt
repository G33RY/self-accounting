package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.util.UUID

/**
 * Every error the API answers is a problem with a stable `code` and a `detail` in the request's
 * language (docs/spring-platform-adoption.md §4.1, step 9): the app's own errors and the
 * framework's, through platform-web's handler and the app's catalogs.
 */
@Import(TestEndpoints::class)
class ProblemDetailsIT : IntegrationTest() {
    private fun ResultActionsDsl.problem(
        status: Int,
        code: String,
    ) = andExpect {
        status { isEqualTo(status) }
        content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
        jsonPath("$.code") { value(code) }
    }

    @Test
    fun `an app error reads in Hungarian for Accept-Language hu and in English by default, with its parameters`() {
        val id = UUID.randomUUID()
        val hu =
            mockMvc
                .get("/api/v1/invoices/$id") { header("Accept-Language", "hu") }
                .problem(404, "error.invoice.notFound")
                .andReturn()
                .response
        // UTF-8 bytes (W3): JSON names no charset, so a client decodes it as UTF-8.
        hu.getContentAsString(Charsets.UTF_8) shouldContain "\"detail\":\"Ez a számla nem található.\""

        mockMvc
            .get("/api/v1/invoices/$id")
            .problem(404, "error.invoice.notFound")
            .andExpect { jsonPath("$.detail") { value("This invoice was not found.") } }
    }

    @Test
    fun `an unknown address, a wrong method and a wrong content type each answer with a code`() {
        mockMvc.get("/api/v1/no-such-thing").problem(404, "request.not_found")
        mockMvc.patch("/api/v1/settings").problem(405, "request.method_not_allowed")
        mockMvc
            .put("/api/v1/settings") {
                contentType = MediaType.TEXT_PLAIN
                content = "language=hu"
            }.problem(415, "request.unsupported_media_type")
    }

    @Test
    fun `malformed JSON is request_malformed, in the request's language`() {
        mockMvc
            .put("/api/v1/settings") {
                contentType = MediaType.APPLICATION_JSON
                content = "{\"language\":"
                header("Accept-Language", "hu")
            }.problem(400, "request.malformed")
            .andExpect { jsonPath("$.detail") { value("A kérést nem sikerült beolvasni.") } }
    }

    @Test
    fun `an unexpected failure is 500 internal and hides its message`() {
        val body =
            mockMvc
                .get("/api/v1/test/failing")
                .problem(500, "internal")
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        body shouldNotContain "secret internals"
        body shouldNotContain "IllegalStateException"
    }

    @Test
    fun `an app error's parameters reach the client next to its code`() {
        mockMvc.post("/api/v1/jobs/no-such-job/run") { idempotencyKey() }.problem(404, "error.job.notFound").andExpect {
            jsonPath("$.params.job") { value("no-such-job") }
        }
    }
}
