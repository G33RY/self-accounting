package hu.gergoimre.selfaccounting.app.platform.web

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.core.io.FileSystemResource
import java.nio.file.Files

class SpaFallbackResolverTest {
    private val root =
        Files.createTempDirectory("spa").also {
            Files.writeString(it.resolve("index.html"), "<html>app</html>")
            Files.createDirectories(it.resolve("assets"))
            Files.writeString(it.resolve("assets/app.js"), "console.log(1)")
        }
    private val resolver = SpaConfig.SpaFallbackResolver(root)
    private val location = FileSystemResource("$root/")

    private fun resolve(path: String) = resolver.resolveResource(null, path, listOf(location), NoChain)?.filename

    private object NoChain : org.springframework.web.servlet.resource.ResourceResolverChain {
        override fun resolveResource(
            request: jakarta.servlet.http.HttpServletRequest?,
            requestPath: String,
            locations: List<org.springframework.core.io.Resource>,
        ) = null

        override fun resolveUrlPath(
            resourcePath: String,
            locations: List<org.springframework.core.io.Resource>,
        ) = null
    }

    @Test
    fun `existing files are served, client routes get index html, missing assets and API paths do not`() {
        resolve("assets/app.js") shouldBe "app.js"
        resolve("filings/12") shouldBe "index.html"
        resolve("") shouldBe "index.html"
        resolve("assets/missing.js") shouldBe null
        resolve("api/unknown") shouldBe null
    }
}
