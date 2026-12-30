package hu.gergoimre.selfaccounting.app.partner

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.partner.internal.TaxpayerLookups
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.osaResponse
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import java.time.Duration

/**
 * The partner-taxpayer-lookup job against a scripted NAV: a lookup NAV refuses or fails is not
 * counted as done, the run says how many failed and is not a success, and a refusal for lack of
 * the technical user's right raises one alert telling the owner what to do.
 */
class TaxpayerLookupFailuresIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @BeforeEach
    fun freshNav() {
        nav.reset()
    }

    @Test
    fun `NAV refusing every lookup for lack of permission fails the run, counts none as looked up and alerts the owner once`() {
        nav.on("queryTaxpayer", status = FORBIDDEN_STATUS) { forbidden() }
        val partners = partnersWithTaxNumbers("11111111-2-42", "22222222-2-42")

        sweep() shouldBe RunOutcome.FAILED

        lastRunSummary("en") shouldBe "Tax numbers looked up at NAV: 0, failed: 2."
        lastRunSummary("hu") shouldBe "NAV-nál lekérdezett adószámok: 0, sikertelen: 2."
        val alerts = openAlerts(PERMISSION_ALERT)
        alerts shouldHaveSize 1
        alerts.single() shouldContain "technical user lacks the right to look up tax numbers"
        alerts.single() shouldContain "Online Számla web interface"
        partners.forEach { taxpayerLookupOf(it) shouldBe "PENDING" }

        // Each partner is tried again on its own row, and the owner is not told again.
        clock.advance(Duration.ofMinutes(5))
        tick()[TaxpayerLookups.JOB] shouldBe RunOutcome.FAILED
        nav.requestsFor("queryTaxpayer") shouldHaveSize 4
        openAlerts(PERMISSION_ALERT) shouldHaveSize 1
        partners.forEach { taxpayerLookupOf(it) shouldBe "PENDING" }
    }

    @Test
    fun `when NAV looks up one tax number and refuses the other, the run counts each and is not a success`() {
        nav.answer("queryTaxpayer") { request ->
            if ("11111111" in request) {
                FakeNavServer.Reply(OK_STATUS, found())
            } else {
                FakeNavServer.Reply(FORBIDDEN_STATUS, forbidden())
            }
        }
        val (found, refused) = partnersWithTaxNumbers("11111111-2-42", "22222222-2-42")

        sweep() shouldBe RunOutcome.FAILED

        lastRunSummary("en") shouldBe "Tax numbers looked up at NAV: 1, failed: 1."
        taxpayerLookupOf(found) shouldBe "FOUND"
        taxpayerLookupOf(refused) shouldBe "PENDING"
        openAlerts(PERMISSION_ALERT) shouldHaveSize 1
    }

    @Test
    fun `a NAV server error is a failed lookup that is tried again, without the permission alert`() {
        nav.on("queryTaxpayer", status = SERVER_ERROR_STATUS) {
            osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "OPERATION_FAILED")
        }
        val (partner) = partnersWithTaxNumbers("11111111-2-42")

        sweep() shouldBe RunOutcome.FAILED

        lastRunSummary("en") shouldBe "Tax numbers looked up at NAV: 0, failed: 1."
        openAlerts(PERMISSION_ALERT) shouldHaveSize 0
        taxpayerLookupOf(partner) shouldBe "PENDING"
        clock.advance(Duration.ofMinutes(5))
        tick()
        nav.requestsFor("queryTaxpayer") shouldHaveSize 2
    }

    @Test
    fun `once the technical user may look up tax numbers, the lookup succeeds and the permission alert closes`() {
        nav.on("queryTaxpayer", status = FORBIDDEN_STATUS) { forbidden() }
        nav.on("queryTaxpayer") { found() }
        val (partner) = partnersWithTaxNumbers("11111111-2-42")
        sweep() shouldBe RunOutcome.FAILED
        openAlerts(PERMISSION_ALERT) shouldHaveSize 1

        clock.advance(Duration.ofMinutes(5))
        tick()[TaxpayerLookups.JOB] shouldBe RunOutcome.SUCCEEDED

        lastRunSummary("en") shouldBe "Tax numbers looked up at NAV: 1."
        taxpayerLookupOf(partner) shouldBe "FOUND"
        openAlerts(PERMISSION_ALERT) shouldHaveSize 0
    }

    /** Partners made from invoices printing [taxNumbers], in that order; their lookups are due. */
    private fun partnersWithTaxNumbers(vararg taxNumbers: String): List<String> {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        taxNumbers.forEachIndexed { i, taxNumber ->
            invoices.importFromSource(
                TestInvoices.purchase("HK-$i", "2026-10-05", 10_000, 2_700, supplier = "Example $i Kft", supplierTaxNumber = taxNumber),
                "test",
            )
        }
        settle()
        return taxNumbers.indices.map { i ->
            jdbc.sql("select partner_id from invoice where invoice_number = 'HK-$i'").query(String::class.java).single()
        }
    }

    /** The minute sweeps until the lookup job does something; that run's outcome. */
    private fun sweep(): RunOutcome? {
        repeat(SWEEPS) {
            clock.advance(Duration.ofMinutes(1))
            tick()[TaxpayerLookups.JOB]?.takeUnless { it == RunOutcome.IDLE }?.let { return it }
        }
        return null
    }

    private fun lastRunSummary(language: String): String? {
        val items =
            read("/api/v1/job-runs", language)["items"].filter { it["job"].asString() == TaxpayerLookups.JOB }
        return items.first()["summary"]?.get("message")?.asString()
    }

    private fun openAlerts(code: String): List<String> =
        jdbc
            .sql("select message from alert where code = :code and acked_at is null")
            .param("code", code)
            .query(String::class.java)
            .list()
            .filterNotNull()

    private fun taxpayerLookupOf(partner: String): String = read("/api/v1/partners/$partner")["taxpayerLookup"].asString()

    private fun read(
        url: String,
        language: String = "en",
    ): JsonNode =
        json.mapper.readTree(
            mockMvc
                .get(url) { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    private fun forbidden() =
        osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "FORBIDDEN", message = "Jogosultság szükséges!")

    private fun found() =
        osaResponse(
            "QueryTaxpayerResponse",
            body =
                "<infoDate>2026-01-01T00:00:00.000Z</infoDate><taxpayerValidity>true</taxpayerValidity>" +
                    "<taxpayerData><taxpayerName>Example Register Kft</taxpayerName>" +
                    "<taxNumberDetail><base:taxpayerId xmlns:base=\"$BASE_NS\">11111111</base:taxpayerId>" +
                    "<base:vatCode xmlns:base=\"$BASE_NS\">2</base:vatCode></taxNumberDetail></taxpayerData>",
        )

    companion object {
        private val nav = FakeNavServer()
        private const val PERMISSION_ALERT = "NAV_TAXPAYER_LOOKUP_FORBIDDEN"
        private const val BASE_NS = "http://schemas.nav.gov.hu/OSA/3.0/base"
        private const val OK_STATUS = 200
        private const val FORBIDDEN_STATUS = 403
        private const val SERVER_ERROR_STATUS = 500
        private const val SWEEPS = 3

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
