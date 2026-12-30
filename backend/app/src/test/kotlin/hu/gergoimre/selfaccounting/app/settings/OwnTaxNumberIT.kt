package hu.gergoimre.selfaccounting.app.settings

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import java.util.UUID

/**
 * The owner's own tax number with none on the server (NAV_TAX_NUMBER empty): the blocker
 * OWN_TAX_NUMBER_NOT_SET asked to edit the server's settings and restart, which nobody can do from
 * the screen. It is entered on the Settings page instead. (invented data)
 */
@TestPropertySource(properties = ["app.nav.tax-number="])
class OwnTaxNumberIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    private fun saveSettings(body: String) =
        mockMvc.put("/api/v1/settings") {
            ifMatch(mockMvc.currentETag("/api/v1/settings"))
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun reasonKeys(id: UUID): List<String> {
        val body =
            mockMvc
                .get("/api/v1/invoices/$id")
                .andReturn()
                .response.contentAsString
        return json.read(body, JsonNode::class.java)["classificationReasons"].toList().map { it["key"].asString() }
    }

    @Test
    fun `the owner enters the tax number in Settings, and the invoices waiting for it are sorted again`() {
        mockMvc.get("/api/v1/settings").andExpect {
            jsonPath("$.ownTaxNumber") { value(null) }
            jsonPath("$.ownTaxNumberSource") { value("NONE") }
        }
        invoices.importFromSource(TestInvoices.purchase("EX-2026-0420", "2026-11-10", 10_000, 2_700), "test")
        settle()
        val id =
            jdbc
                .sql("select id from invoice where invoice_number = 'EX-2026-0420'")
                .query(UUID::class.java)
                .single()
        reasonKeys(id) shouldContain "issue.OWN_TAX_NUMBER_NOT_SET"

        saveSettings("""{"language":"en","ownTaxNumber":"12345676 1 42"}""").andExpect {
            status { isOk() }
            jsonPath("$.ownTaxNumber") { value(TestInvoices.OWN_TAX_NUMBER) }
            jsonPath("$.ownTaxNumberSource") { value("SETTINGS") }
        }
        settle()

        reasonKeys(id) shouldNotContain "issue.OWN_TAX_NUMBER_NOT_SET"
        count("audit_log", "action = 'SETTINGS_CHANGE' and details->'ownTaxNumber' is not null") shouldBe 1
    }

    @Test
    fun `a number that is not a whole adószám with a correct check digit is refused and nothing is saved`() {
        // 12345676 alone is only the törzsszám.
        for (wrong in listOf("12345676", "not a number")) {
            saveSettings("""{"language":"en","ownTaxNumber":"$wrong"}""").andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("error.settings.ownTaxNumberInvalid") }
            }
        }
        // Found in the browser review: all 11 digits entered, but the check digit wrong (12345678: it would
        // be 6). The message names the check digit instead of asking for all 11 digits.
        saveSettings("""{"language":"en","ownTaxNumber":"12345678-1-11"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.settings.ownTaxNumberCheckDigit") }
            jsonPath("$.detail") {
                value("In “12345678-1-11” the eighth digit, the check digit, does not match the first seven: check the number for a typo.")
            }
        }
        mockMvc.get("/api/v1/settings").andExpect { jsonPath("$.ownTaxNumberSource") { value("NONE") } }
    }
}

/** NAV_TAX_NUMBER set on the server, as on a working install: it wins, and the Settings page shows it read-only. */
class OwnTaxNumberEnvIT : IntegrationTest() {
    @Test
    fun `the server's tax number is shown with its source and cannot be changed in Settings`() {
        mockMvc.get("/api/v1/settings").andExpect {
            jsonPath("$.ownTaxNumber") { value(TestInvoices.OWN_TAX_NUMBER) }
            jsonPath("$.ownTaxNumberSource") { value("ENV") }
        }
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"language":"en","ownTaxNumber":"87654323-2-42"}"""
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("error.settings.ownTaxNumberFromEnv") }
            }
    }
}
