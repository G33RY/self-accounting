package hu.gergoimre.selfaccounting.app.partner

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.partner.internal.TaxpayerLookups
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.osaResponse
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.util.UUID

/**
 * "Look up again" on a partner whose NAV taxpayer lookup gave up (e.g. while the technical user lacked
 * the right): the owner puts it back in line for the partner-taxpayer-lookup sweep, which looks it up.
 */
class TaxpayerLookupAgainIT : IntegrationTest() {
    @BeforeEach
    fun freshNav() {
        nav.reset()
    }

    @Test
    fun `a lookup that gave up is put back in line, the next sweep looks it up, and the audit log says who asked`() {
        nav.on("queryTaxpayer", status = FORBIDDEN_STATUS) { forbidden() }
        val partner = partnerWithTaxNumber("11111111-2-42")
        sweepUntil(partner, "GAVE_UP")
        nav.reset()
        nav.on("queryTaxpayer") { found(valid = true) }

        mockMvc
            .post("/api/v1/partners/$partner/taxpayer-lookup") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/partners/$partner"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.taxpayerLookup") { value("PENDING") }
            }
        taxpayerLookupOf(partner) shouldBe "PENDING"

        clock.advance(Duration.ofMinutes(1))
        tick()[TaxpayerLookups.JOB] shouldBe RunOutcome.SUCCEEDED
        taxpayerLookupOf(partner) shouldBe "FOUND"
        count("audit_log", "action = 'PARTNER_TAXPAYER_LOOKUP_REQUESTED' and actor = '$TEST_OWNER'") shouldBe 1
    }

    @Test
    fun `a lookup that is pending, found or invalid is not asked again, and nothing changes`() {
        nav.on("queryTaxpayer") { request -> found(valid = "33333333" !in request) }
        val found = partnerWithTaxNumber("22222222-2-42")
        val invalid = partnerWithTaxNumber("33333333-2-42")
        sweepUntil(found, "FOUND")
        taxpayerLookupOf(invalid) shouldBe "INVALID"
        // Added after the sweep, so its lookup still waits.
        val pending = partnerWithTaxNumber("11111111-2-42")

        mapOf(pending to "PENDING", found to "FOUND", invalid to "INVALID").forEach { (partner, state) ->
            val etag = mockMvc.currentETag("/api/v1/partners/$partner")
            mockMvc
                .post("/api/v1/partners/$partner/taxpayer-lookup") {
                    idempotencyKey()
                    ifMatch(etag)
                }.andExpect {
                    status { isConflict() }
                    jsonPath("$.code") { value("error.partner.lookupNotGivenUp") }
                }
            taxpayerLookupOf(partner) shouldBe state
            mockMvc.currentETag("/api/v1/partners/$partner") shouldBe etag
        }
        count("audit_log", "action = 'PARTNER_TAXPAYER_LOOKUP_REQUESTED'") shouldBe 0
    }

    @Test
    fun `the same request sent again with its idempotency key does nothing twice`() {
        nav.on("queryTaxpayer", status = FORBIDDEN_STATUS) { forbidden() }
        val partner = partnerWithTaxNumber("11111111-2-42")
        sweepUntil(partner, "GAVE_UP")
        val key = UUID.randomUUID().toString()
        val etag = mockMvc.currentETag("/api/v1/partners/$partner")

        repeat(2) {
            mockMvc
                .post("/api/v1/partners/$partner/taxpayer-lookup") {
                    header("Idempotency-Key", key)
                    ifMatch(etag)
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.taxpayerLookup") { value("PENDING") }
                }
        }

        count("audit_log", "action = 'PARTNER_TAXPAYER_LOOKUP_REQUESTED'") shouldBe 1
        read("/api/v1/partners/$partner")["version"].asInt() shouldBe etag.trim('"').toInt() + 1
    }

    /** A partner the owner adds with [taxNumber]; its NAV lookup is due. */
    private fun partnerWithTaxNumber(taxNumber: String): String =
        json.mapper
            .readTree(
                mockMvc
                    .post("/api/v1/partners") {
                        idempotencyKey()
                        contentType = MediaType.APPLICATION_JSON
                        content = """{"displayName":"Example $taxNumber Kft","identifiers":[{"kind":"HU_TAX","value":"$taxNumber"}]}"""
                    }.andExpect { status { isCreated() } }
                    .andReturn()
                    .response.contentAsString,
            )["id"]
            .asString()

    /** Runs the minute sweep, hours apart so every retry is due, until [partner]'s lookup reads [state]. */
    private fun sweepUntil(
        partner: String,
        state: String,
    ) {
        repeat(MAX_SWEEPS) {
            clock.advance(Duration.ofHours(7))
            tick()
            if (taxpayerLookupOf(partner) == state) return
        }
        error("partner $partner never reached $state")
    }

    private fun taxpayerLookupOf(partner: String): String = read("/api/v1/partners/$partner")["taxpayerLookup"].asString()

    private fun read(url: String): JsonNode =
        json.mapper.readTree(
            mockMvc
                .get(url)
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    private fun forbidden() =
        osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "FORBIDDEN", message = "Jogosultság szükséges!")

    private fun found(valid: Boolean) =
        osaResponse(
            "QueryTaxpayerResponse",
            body =
                "<infoDate>2026-01-01T00:00:00.000Z</infoDate><taxpayerValidity>$valid</taxpayerValidity>" +
                    if (valid) {
                        "<taxpayerData><taxpayerName>Example Register Kft</taxpayerName>" +
                            "<taxNumberDetail><base:taxpayerId xmlns:base=\"$BASE_NS\">11111111</base:taxpayerId>" +
                            "<base:vatCode xmlns:base=\"$BASE_NS\">2</base:vatCode></taxNumberDetail></taxpayerData>"
                    } else {
                        ""
                    },
        )

    companion object {
        private val nav = FakeNavServer()
        private const val BASE_NS = "http://schemas.nav.gov.hu/OSA/3.0/base"
        private const val FORBIDDEN_STATUS = 403
        private const val MAX_SWEEPS = 10

        /** NAV Online Számla at the fake server, with invented credentials. */
        @JvmStatic
        @DynamicPropertySource
        fun navProperties(registry: DynamicPropertyRegistry) {
            registry.add("app.nav.base-url") { nav.baseUrl.toString() }
            registry.add("app.nav.login") { "testlogin01" }
            registry.add("app.nav.password") { "test-password" }
            registry.add("app.nav.sign-key") { "ab-cdef-0123456789abcdef0123TEST" }
            registry.add("app.nav.exchange-key") { "0123456789ABCDEF" }
            registry.add("app.nav.software-id") { TEST_SOFTWARE.softwareId }
            registry.add("app.nav.software-dev-tax-number") { TEST_SOFTWARE.softwareDevTaxNumber }
        }
    }
}
