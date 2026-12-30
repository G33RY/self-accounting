package hu.gergoimre.selfaccounting.app.nav

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.idempotencyKey
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put

/** Tests run without NAV credentials, so the invoice source is not connected here. */
class NavSyncButtonIT : IntegrationTest() {
    @Test
    fun `without a NAV connection the sync button says so at once and starts no run`() {
        mockMvc.put("/api/v1/profile") {
            contentType = MediaType.APPLICATION_JSON
            content = TestProfiles.json()
        }

        mockMvc.post("/api/v1/sync/nav") { idempotencyKey() }.andExpect {
            status { isConflict() }
            jsonPath("$.detail") { value("The NAV invoice source is not connected.") }
        }

        count("job_run", "job = 'nav-sync'") shouldBe 0
    }
}
