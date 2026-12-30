package hu.gergoimre.selfaccounting.app.health

import hu.gergoimre.selfaccounting.app.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.get

class HealthIT : IntegrationTest() {
    @Test
    fun `(g) the public health is exactly the status, uncached, with or without a token`() {
        listOf<String?>(null, personToken()).forEach { token ->
            anonymous
                .get("/api/v1/health") { token?.let { header(HttpHeaders.AUTHORIZATION, it) } }
                .andExpect {
                    status { isOk() }
                    content { json("""{"status":"UP"}""", JsonCompareMode.STRICT) }
                    header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                }
        }
    }

    @Test
    fun `the owner's details show the database up, Telegram not configured and nothing needing attention`() {
        mockMvc.get("/api/v1/operations/health").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
            jsonPath("$.database") { value(true) }
            jsonPath("$.telegram.enabled") { value(false) }
            jsonPath("$.jobs.gaveUp") { isEmpty() }
            jsonPath("$.jobs.undeliveredEvents") { value(0) }
        }
    }

    @Test
    fun `the owner's details say NAV is not connected while no NAV credentials are set`() {
        mockMvc.get("/api/v1/operations/health").andExpect {
            status { isOk() }
            jsonPath("$.navConnected") { value(false) }
        }
    }

    @Test
    fun `only the owner reads the details`() {
        anonymous.get("/api/v1/operations/health") { header(HttpHeaders.AUTHORIZATION, serviceToken()) }.andExpect {
            status { isForbidden() }
        }
    }

    @Test
    fun `the OpenAPI document is served for the frontend client generator`() {
        mockMvc.get("/api/openapi.json").andExpect {
            status { isOk() }
            jsonPath("$.paths['/api/v1/filings/{id}/approve']") { exists() }
            jsonPath("$.paths['/api/v1/intake/email']") { exists() }
        }
    }
}
