package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.boot.web.server.MimeMappings
import org.springframework.boot.web.server.WebServerFactoryCustomizer
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.http.CacheControl
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.resource.PathResourceResolver
import java.nio.file.Path
import java.time.Duration

/**
 * Serves the built frontend from APP_STATIC_DIR. A GET for a path without a file extension that is
 * not an API path gets index.html, so client-side routes survive a reload; `/` itself is forwarded
 * there because Spring never asks a resource resolver for the empty path.
 *
 * Vite puts content-hashed files under `/assets/`: they are cached for a year as immutable. Every
 * other file (index.html, sw.js, the manifest) is revalidated on each load, so a new deploy is
 * picked up at once. Setting Cache-Control here also keeps Spring Security's `no-store` default off.
 */
@Configuration
class SpaConfig(
    private val props: AppProperties,
) : WebMvcConfigurer {
    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        if (props.staticDir.isBlank()) return
        val root = root()
        registry
            .addResourceHandler("/assets/**")
            .addResourceLocations(FileSystemResource("$root/assets/"))
            .setCacheControl(CacheControl.maxAge(HASHED_ASSET_MAX_AGE).cachePublic().immutable())
        registry
            .addResourceHandler("/**")
            .addResourceLocations(FileSystemResource("$root/"))
            .setCacheControl(CacheControl.noCache())
            .resourceChain(false)
            .addResolver(SpaFallbackResolver(root))
    }

    override fun addViewControllers(registry: ViewControllerRegistry) {
        if (props.staticDir.isBlank()) return
        registry.addViewController("/").setViewName("forward:/index.html")
    }

    /** The web app manifest's registered type (W3C Web App Manifest); Tomcat's defaults do not know `.webmanifest`. */
    @Bean
    fun manifestMimeType() =
        WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> {
            it.addMimeMappings(MimeMappings(mapOf("webmanifest" to "application/manifest+json")))
        }

    private fun root(): Path = Path.of(props.staticDir).toAbsolutePath().normalize()

    private companion object {
        /** Built assets carry a content hash in their name, so a browser may keep them for a year. */
        val HASHED_ASSET_MAX_AGE: Duration = Duration.ofDays(365)
    }

    class SpaFallbackResolver(
        private val root: Path,
    ) : PathResourceResolver() {
        override fun getResource(
            resourcePath: String,
            location: Resource,
        ): Resource? {
            if (resourcePath.startsWith("api/") || resourcePath == "api") return null
            super.getResource(resourcePath, location)?.let { return it }
            val lastSegment = resourcePath.substringAfterLast('/')
            if (lastSegment.contains('.')) return null
            val index = FileSystemResource(root.resolve("index.html"))
            return if (index.exists()) index else null
        }
    }
}
