package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * The jar-served frontend over real HTTP (Tomcat, not MockMvc, because `/` is a servlet forward and
 * the manifest type comes from Tomcat's MIME table): the root and deep links get index.html,
 * hashed assets are cached for a year, everything else is revalidated.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    // Same settings as IntegrationTest; this annotation replaces the inherited one to get a real port.
    properties = [
        "app.scheduling.enabled=false",
        "app.storage.kind=local",
        "app.telegram.bot-token=",
        "app.anthropic.api-key=",
        "app.owner-tax-id=8123456789",
        "app.nav.tax-number=12345676-1-42",
    ],
)
class SpaIT : IntegrationTest() {
    @LocalServerPort
    var port: Int = 0

    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    private fun get(
        path: String,
        authorization: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("http://localhost:$port$path"))
                .timeout(Duration.ofSeconds(10))
                .apply { authorization?.let { header(HttpHeaders.AUTHORIZATION, it) } }
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    @Test
    fun `the root and a client-side route return index html, revalidated on every load`() {
        for (path in listOf("/", "/bevallasok/12")) {
            val response = get(path)
            response.statusCode() shouldBe 200
            response.body() shouldContain "<div id=\"app\">"
            response.headers().firstValue("Cache-Control").orElse("") shouldBe "no-cache"
        }
    }

    @Test
    fun `an unknown API path stays a JSON 404, not index html`() {
        val response = get("/api/unknown", personToken())

        response.statusCode() shouldBe 404
        response.headers().firstValue("Content-Type").orElse("") shouldStartWith "application/problem+json"
    }

    @Test
    fun `hashed assets are public and immutable for a year, the service worker and manifest are not`() {
        get("/assets/index-3f9a1c.js").let {
            it.statusCode() shouldBe 200
            it.headers().firstValue("Cache-Control").orElse("") shouldBe "max-age=31536000, public, immutable"
        }
        get("/sw.js").headers().firstValue("Cache-Control").orElse("") shouldBe "no-cache"
        get("/manifest.webmanifest").let {
            it.statusCode() shouldBe 200
            it.headers().firstValue("Content-Type").orElse("") shouldStartWith "application/manifest+json"
            it.headers().firstValue("Cache-Control").orElse("") shouldBe "no-cache"
        }
        get("/assets/missing-0000.js").statusCode() shouldBe 404
    }

    companion object {
        private val dist: Path =
            Files.createTempDirectory("spa-dist").also { root ->
                Files.writeString(root.resolve("index.html"), "<!doctype html><div id=\"app\"></div>")
                Files.writeString(root.resolve("sw.js"), "self.addEventListener('fetch', () => {})")
                Files.writeString(root.resolve("manifest.webmanifest"), "{\"name\":\"EV\"}")
                Files.createDirectories(root.resolve("assets"))
                Files.writeString(root.resolve("assets/index-3f9a1c.js"), "console.log(1)")
            }

        @JvmStatic
        @DynamicPropertySource
        fun staticDir(registry: DynamicPropertyRegistry) {
            registry.add("app.static-dir") { dist.toString() }
        }
    }
}
