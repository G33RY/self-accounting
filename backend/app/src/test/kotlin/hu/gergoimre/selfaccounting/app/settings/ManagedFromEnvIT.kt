package hu.gergoimre.selfaccounting.app.settings

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.settings.api.Settings
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.LocalDate

/** MANAGED_FROM set on the server: it wins over the Settings page, which shows it read-only. */
@TestPropertySource(properties = ["app.managed-from=2026-11-01"])
class ManagedFromEnvIT : IntegrationTest() {
    @Autowired lateinit var repo: Filings

    private fun settings(body: String) =
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.also { settle() }

    @Test
    fun `the server's date is shown with its source and decides the periods, whatever the Settings page held`() {
        // The base test stores 2020-01-01 as if set on the Settings page.
        mockMvc.get("/api/v1/settings").andExpect {
            jsonPath("$.managedFrom") { value("2026-11-01") }
            jsonPath("$.managedFromSource") { value("ENV") }
        }
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()

        repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-10-01")).first().state shouldBe FilingState.EXTERNAL
        repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first().state shouldBe FilingState.BLOCKED
    }

    @Test
    fun `the Settings page cannot change it, but saving the other settings with the same date works`() {
        settings("""{"language":"hu","managedFrom":"2027-01-01"}""").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("error.settings.managedFromFromEnv") }
        }
        settings("""{"language":"en","managedFrom":"2026-11-01","openingVatCarryForward":4}""").andExpect {
            status { isOk() }
            jsonPath("$.language") { value("en") }
            jsonPath("$.openingVatCarryForward") { value(4) }
        }
        mockMvc.get("/api/v1/settings").andExpect { jsonPath("$.managedFrom") { value("2026-11-01") } }
    }
}
