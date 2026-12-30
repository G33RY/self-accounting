package hu.gergoimre.selfaccounting.app.health

import hu.gergoimre.selfaccounting.app.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.boot.health.contributor.AbstractHealthIndicator
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.json.JsonCompareMode
import org.springframework.test.web.servlet.get

/**
 * A failing app (docs/spring-platform-adoption.md §4.8, row 10 (g)): 503 with `{"status":"DOWN"}`
 * and nothing else, for everyone, even when a check throws; the owner's details say what is down.
 */
@Import(HealthDownIT.Failing::class)
class HealthDownIT : IntegrationTest() {
    @TestConfiguration
    class Failing {
        /** A check that throws, as an unreachable dependency's would. */
        @Bean
        fun brokenDependency() =
            object : AbstractHealthIndicator() {
                override fun doHealthCheck(builder: Health.Builder): Unit = error("connection refused")
            }
    }

    @Test
    fun `everyone gets 503 DOWN and no reason, never a problem body`() {
        listOf<String?>(null, personToken()).forEach { token ->
            anonymous
                .get("/api/v1/health") { token?.let { header(HttpHeaders.AUTHORIZATION, it) } }
                .andExpect {
                    status { isServiceUnavailable() }
                    content { json("""{"status":"DOWN"}""", JsonCompareMode.STRICT) }
                    header { string(HttpHeaders.CACHE_CONTROL, "no-store") }
                }
        }
    }

    @Test
    fun `the owner's details still answer`() {
        mockMvc.get("/api/v1/operations/health").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("DOWN") }
            jsonPath("$.database") { value(true) }
        }
    }
}
