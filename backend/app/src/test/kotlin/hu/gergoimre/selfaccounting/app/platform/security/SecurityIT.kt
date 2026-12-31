package hu.gergoimre.selfaccounting.app.platform.security

import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import hu.gergoimre.platform.security.edge.LocalEdgeConfiguration
import hu.gergoimre.platform.security.edge.LocalTokenMinter
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.platform.security.edge.SpaSecurityConfiguration
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.util.ReflectionTestUtils
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.web.bind.annotation.RequestMethod
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.time.Clock
import java.util.UUID

/**
 * Who reaches what (docs/spring-platform-adoption.md §4.2, row 10 (a)–(e), (h)): platform-security's
 * API chain with the local edge, which checks real signed tokens in Cloudflare Access's claim shapes
 * as the Cloudflare edge does, only with the local edge's own key.
 */
class SecurityIT : IntegrationTest() {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    lateinit var handlers: RequestMappingHandlerMapping

    @Autowired
    lateinit var appClock: Clock

    @Autowired
    lateinit var localEdge: LocalEdgeConfiguration

    private fun mail() = TestMails.mail("a@example.com", "x")

    @Test
    fun `(a) without a token every API endpoint is 401, except the health status`() {
        val endpoints =
            handlers.handlerMethods.keys.flatMap { info ->
                val methods = info.methodsCondition.methods.ifEmpty { setOf(RequestMethod.GET) }
                info.patternValues.flatMap { pattern -> methods.map { HttpMethod.valueOf(it.name) to concrete(pattern) } }
            }
        endpoints.shouldNotBeEmpty()
        assertSoftly {
            // Outside /api is the frontend's chain, (h); Boot's /error is there.
            endpoints.filter { (_, path) -> path.startsWith("/api/") && path != "/api/v1/health" }.forEach { (method, path) ->
                withClue("$method $path") {
                    anonymous
                        .perform(MockMvcRequestBuilders.request(method, path))
                        .andReturn()
                        .response.status shouldBe 401
                }
            }
        }
    }

    /** A request path for [pattern], its variables filled with values the endpoint could take. */
    private fun concrete(pattern: String): String =
        pattern.replace(Regex("\\{([^}]+)}")) { variable ->
            when (variable.groupValues[1]) {
                "year" -> "2026"
                "name" -> "nav-sync"
                else -> UUID.randomUUID().toString()
            }
        }

    @Test
    fun `(b) the e-mail Worker's token delivers mail and reaches nothing else`() {
        anonymous
            .post("/api/v1/intake/email") {
                header(HttpHeaders.AUTHORIZATION, serviceToken())
                idempotencyKey()
                contentType = MediaType.parseMediaType("message/rfc822")
                content = mail()
            }.andExpect { status { isAccepted() } }
        anonymous.get("/api/v1/dashboard") { header(HttpHeaders.AUTHORIZATION, serviceToken()) }.andExpect { status { isForbidden() } }
        anonymous.get("/api/v1/invoices") { header(HttpHeaders.AUTHORIZATION, serviceToken()) }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `the asset library needs the asset authorities, which the e-mail Worker's token does not hold`() {
        val asset = UUID.randomUUID()
        anonymous.get("/api/v1/assets") { header(HttpHeaders.AUTHORIZATION, serviceToken()) }.andExpect { status { isForbidden() } }
        anonymous.get("/api/v1/assets/$asset") { header(HttpHeaders.AUTHORIZATION, serviceToken()) }.andExpect { status { isForbidden() } }
        anonymous
            .post("/api/v1/assets") {
                header(HttpHeaders.AUTHORIZATION, serviceToken())
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isForbidden() } }
        anonymous
            .patch("/api/v1/assets/$asset") {
                header(HttpHeaders.AUTHORIZATION, serviceToken())
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isForbidden() } }
        anonymous
            .delete(
                "/api/v1/assets/$asset",
            ) { header(HttpHeaders.AUTHORIZATION, serviceToken()) }
            .andExpect { status { isForbidden() } }
        // A line's asset mark changes an invoice: it needs the invoice write authority, as a correction does.
        anonymous
            .put("/api/v1/invoices/${UUID.randomUUID()}/lines/1/asset-mark") {
                header(HttpHeaders.AUTHORIZATION, serviceToken())
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isForbidden() } }
    }

    @Test
    fun `(c) the owner cannot deliver mail as the Worker`() {
        anonymous
            .post("/api/v1/intake/email") {
                header(HttpHeaders.AUTHORIZATION, personToken())
                idempotencyKey()
                contentType = MediaType.parseMediaType("message/rfc822")
                content = mail()
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { exists() }
            }
    }

    @Test
    fun `(d) any person Access lets in is the owner`() {
        anonymous.get("/api/v1/dashboard") { header(HttpHeaders.AUTHORIZATION, personToken("someone@example.test")) }.andExpect {
            status { isOk() }
        }
        anonymous.get("/api/v1/jobs") { header(HttpHeaders.AUTHORIZATION, personToken("someone@example.test")) }.andExpect {
            status { isOk() }
        }
    }

    @Test
    fun `(e) an unknown service token, another audience, another issuer or a forged token is 401`() {
        anonymous.get("/api/v1/dashboard") { header(HttpHeaders.AUTHORIZATION, serviceToken("watchdog.unknown")) }.andExpect {
            status { isUnauthorized() }
        }
        // The edge's key with this application's issuer and audience is let in, so each refusal below is
        // the audience's, the issuer's or the signature's.
        val genuine = LocalTokenMinter(edgeKey(), appClock, "local-edge", "local")
        anonymous
            .get("/api/v1/dashboard") { header(HttpHeaders.AUTHORIZATION, bearer(genuine.mintForHuman(TEST_OWNER, TOKEN_LIFETIME))) }
            .andExpect { status { isOk() } }
        val otherAudience = LocalTokenMinter(edgeKey(), appClock, "local-edge", "another-application")
        val otherIssuer = LocalTokenMinter(edgeKey(), appClock, "another-team", "local")
        val forged = LocalTokenMinter(RSAKeyGenerator(2048).keyID("local-edge").generate(), appClock, "local-edge", "local")
        listOf(otherAudience, otherIssuer, forged).forEach { minter ->
            anonymous
                .get("/api/v1/dashboard") {
                    header(HttpHeaders.AUTHORIZATION, bearer(minter.mintForHuman(TEST_OWNER, TOKEN_LIFETIME)))
                }.andExpect { status { isUnauthorized() } }
        }
        anonymous.get("/api/v1/dashboard") { header(HttpHeaders.AUTHORIZATION, "Bearer not-a-token") }.andExpect {
            status { isUnauthorized() }
        }
    }

    @Test
    fun `(h) the API sends its own CSP, the frontend its CSP, and a path outside both is still covered`() {
        mockMvc.get("/api/v1/dashboard").andExpect {
            header { string("Content-Security-Policy", "default-src 'none'") }
        }
        listOf("/settings", "/.well-known/anything").forEach { path ->
            anonymous.get(path).andExpect {
                header { string("Content-Security-Policy-Report-Only", SpaSecurityConfiguration.SPA_CONTENT_SECURITY_POLICY) }
                header { string("X-Frame-Options", "DENY") }
            }
        }
    }

    /**
     * The key this run's local edge signs and checks tokens with. The library makes it in memory at
     * start and hands it only to its own minter, so a token for another audience or issuer can be
     * signed with it only by reading it from the edge's configuration.
     */
    private fun edgeKey(): RSAKey = ReflectionTestUtils.getField(localEdge, "jwk") as RSAKey
}
