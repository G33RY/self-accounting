package hu.gergoimre.selfaccounting.app.health

import hu.gergoimre.platform.security.edge.LocalTokenMinter
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.IntegrationTest.Companion.TEST_OWNER
import hu.gergoimre.selfaccounting.app.IntegrationTest.Companion.TOKEN_LIFETIME
import hu.gergoimre.selfaccounting.app.IntegrationTest.Companion.bearer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementServerProperties
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalManagementPort
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Actuator answers on its own loopback port: the container's healthcheck needs no token there, gets
 * the status and nothing else, and the app's own port does not serve actuator.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    // Same settings as IntegrationTest; this annotation replaces the inherited one to get real ports.
    properties = [
        "app.scheduling.enabled=false",
        "app.storage.kind=local",
        "app.telegram.bot-token=",
        "app.anthropic.api-key=",
        "app.owner-tax-id=8123456789",
        "app.nav.tax-number=12345676-1-42",
        "management.server.port=0",
    ],
)
class ManagementPortIT : IntegrationTest() {
    @Autowired
    lateinit var minter: LocalTokenMinter

    @LocalServerPort
    var appPort: Int = 0

    @LocalManagementPort
    var managementPort: Int = 0

    @Autowired
    lateinit var management: ManagementServerProperties

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    private fun get(
        port: Int,
        path: String,
        owner: Boolean = false,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("http://127.0.0.1:$port$path"))
                .timeout(Duration.ofSeconds(10))
                .apply { if (owner) header(HttpHeaders.AUTHORIZATION, bearer(minter.mintForHuman(TEST_OWNER, TOKEN_LIFETIME))) }
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    @Test
    fun `the management port answers UP without a JWT and shows no details`() {
        val health = get(managementPort, "/actuator/health")

        health.statusCode() shouldBe 200
        health.body() shouldContain "\"status\":\"UP\""
        health.body() shouldNotContain "components"
        health.body() shouldNotContain "details"
    }

    @Test
    fun `readiness is UP for the container healthcheck`() {
        val readiness = get(managementPort, "/actuator/health/readiness")

        readiness.statusCode() shouldBe 200
        readiness.body() shouldContain "\"status\":\"UP\""
    }

    @Test
    fun `the management port listens on loopback only`() {
        management.address?.isLoopbackAddress shouldBe true
    }

    @Test
    fun `only health is exposed, even to the owner`() {
        get(managementPort, "/actuator/env", owner = true).statusCode() shouldBe 404
        get(managementPort, "/actuator/metrics", owner = true).statusCode() shouldBe 404
    }

    @Test
    fun `the app's own port does not serve actuator`() {
        get(appPort, "/actuator/health").statusCode() shouldNotBe 200
    }
}
