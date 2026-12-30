package hu.gergoimre.selfaccounting.app.nav

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.nav.FakeNavServer
import hu.gergoimre.selfaccounting.nav.FakeNavServer.Companion.osaResponse
import hu.gergoimre.selfaccounting.nav.TEST_SOFTWARE
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put

/**
 * The nav-sync job against a scripted NAV: a refusal for lack of the technical user's right fails the
 * run as any NAV error does, and also keeps one alert open that says which right to give, until a
 * fetch succeeds.
 */
class NavSyncPermissionIT : IntegrationTest() {
    @BeforeEach
    fun freshNavAndProfile() {
        nav.reset()
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    @Test
    fun `NAV refusing the invoice query for lack of permission fails the run and keeps one alert open, however many runs`() {
        nav.on("queryInvoiceDigest", status = FORBIDDEN_STATUS) { forbidden() }

        syncNow() shouldBe RunOutcome.FAILED

        val alerts = openAlerts(PERMISSION_ALERT)
        alerts shouldHaveSize 1
        alerts.single() shouldContain "technical user lacks the right to query invoices"
        alerts.single() shouldContain "Jogosultságok módosítása"
        alerts.single() shouldContain "Számlák lekérdezése"

        syncNow() shouldBe RunOutcome.FAILED
        openAlerts(PERMISSION_ALERT) shouldHaveSize 1
    }

    @Test
    fun `NAV refusing an invoice's data for lack of permission raises the same alert`() {
        nav.on("queryInvoiceDigest") { oneInvoiceListed() }
        nav.on("queryInvoiceData", status = FORBIDDEN_STATUS) { forbidden() }

        syncNow() shouldBe RunOutcome.FAILED

        openAlerts(PERMISSION_ALERT) shouldHaveSize 1
    }

    @Test
    fun `once the technical user may query invoices, the next sync succeeds and the alert closes`() {
        nav.on("queryInvoiceDigest", status = FORBIDDEN_STATUS) { forbidden() }
        syncNow() shouldBe RunOutcome.FAILED
        openAlerts(PERMISSION_ALERT) shouldHaveSize 1

        nav.reset()
        nav.on("queryInvoiceDigest") { noInvoices() }
        syncNow() shouldBe RunOutcome.SUCCEEDED

        openAlerts(PERMISSION_ALERT) shouldHaveSize 0
    }

    @Test
    fun `a NAV server error fails the run without the permission alert`() {
        nav.on("queryInvoiceDigest", status = SERVER_ERROR_STATUS) {
            osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "OPERATION_FAILED")
        }

        syncNow() shouldBe RunOutcome.FAILED

        openAlerts(PERMISSION_ALERT) shouldHaveSize 0
    }

    /** Presses the NAV sync button and waits for the run. */
    private fun syncNow(): RunOutcome =
        awaitRun(mockMvc.post("/api/v1/sync/nav") { idempotencyKey() }.andExpect { status { isAccepted() } })

    private fun openAlerts(code: String): List<String> =
        jdbc
            .sql("select message from alert where code = :code and acked_at is null")
            .param("code", code)
            .query(String::class.java)
            .list()
            .filterNotNull()

    private fun forbidden() =
        osaResponse("GeneralErrorResponse", funcCode = "ERROR", errorCode = "FORBIDDEN", message = "Jogosultság szükséges!")

    private fun noInvoices() =
        osaResponse(
            "QueryInvoiceDigestResponse",
            body = "<invoiceDigestResult><currentPage>1</currentPage><availablePage>1</availablePage></invoiceDigestResult>",
        )

    private fun oneInvoiceListed() =
        osaResponse(
            "QueryInvoiceDigestResponse",
            body =
                "<invoiceDigestResult><currentPage>1</currentPage><availablePage>1</availablePage>" +
                    "<invoiceDigest><invoiceNumber>EX-2026-1</invoiceNumber><invoiceOperation>CREATE</invoiceOperation>" +
                    "<invoiceCategory>NORMAL</invoiceCategory><invoiceIssueDate>2026-07-01</invoiceIssueDate>" +
                    "<supplierTaxNumber>11111111</supplierTaxNumber><supplierName>Example Supplier Kft</supplierName>" +
                    "<invoiceNetAmountHUF>1000</invoiceNetAmountHUF><insDate>2026-07-01T10:00:00.000Z</insDate></invoiceDigest>" +
                    "</invoiceDigestResult>",
        )

    companion object {
        private val nav = FakeNavServer()
        private const val PERMISSION_ALERT = "NAV_INVOICE_QUERY_FORBIDDEN"
        private const val FORBIDDEN_STATUS = 403
        private const val SERVER_ERROR_STATUS = 500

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
