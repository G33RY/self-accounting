package hu.gergoimre.selfaccounting.app.platform.security.edge

import hu.gergoimre.platform.security.PlatformSecurityProperties
import hu.gergoimre.platform.security.chain.SameOriginFilter
import hu.gergoimre.platform.security.edge.EdgeJwtCustomizer
import hu.gergoimre.platform.web.error.Problems
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.AccessDeniedHandler
import org.springframework.security.web.access.intercept.AuthorizationFilter
import tools.jackson.databind.json.JsonMapper

/**
 * Every request outside the API (the paths platform.security.api.path-patterns leaves out): the built frontend
 * (docs/spring-platform-adoption.md §4.2, S2). A catch-all ordered after the platform's API chain, so
 * no path is ever left without a chain. Behind Access it is authenticated like the API (Access adds
 * its header to every request); with the local edge vite serves the SPA, so it is open. It sends the
 * SPA's Content-Security-Policy instead of the API's `default-src 'none'`, and runs the same
 * same-origin check as the API chain.
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class SpaSecurityConfiguration(
    private val properties: PlatformSecurityProperties,
    private val authEntryPoint: AuthenticationEntryPoint,
    private val accessDeniedHandler: AccessDeniedHandler,
    private val problems: Problems,
    private val objectMapper: JsonMapper,
) {
    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE)
    fun spaChain(
        http: HttpSecurity,
        edgeJwt: EdgeJwtCustomizer,
    ): SecurityFilterChain {
        // No securityMatcher: platform-security accepts only a chain matching any request as the one that
        // covers the paths its API chain leaves out, and refuses to start without one.
        http
            .csrf { it.disable() }
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            .headers {
                it.contentSecurityPolicy { csp -> csp.policyDirectives(SPA_CONTENT_SECURITY_POLICY).reportOnly() }
                it.httpStrictTransportSecurity { hsts -> hsts.includeSubDomains(true) }
                it.frameOptions { frame -> frame.deny() }
            }.exceptionHandling {
                it.authenticationEntryPoint(authEntryPoint)
                it.accessDeniedHandler(accessDeniedHandler)
            }
        if (properties.sameOriginCheckEnabled()) {
            http.addFilterBefore(SameOriginFilter(properties.cors.allowedOrigins, problems, objectMapper), AuthorizationFilter::class.java)
        }
        if (properties.edge == PlatformSecurityProperties.EDGE_LOCAL) {
            http.authorizeHttpRequests { it.anyRequest().permitAll() }
        } else {
            http.authorizeHttpRequests { it.anyRequest().authenticated() }.oauth2ResourceServer { resourceServer ->
                resourceServer.jwt(edgeJwt)
                resourceServer.authenticationEntryPoint(authEntryPoint)
                resourceServer.accessDeniedHandler(accessDeniedHandler)
            }
        }
        return http.build()
    }

    companion object {
        /** Where the browser reports a violation of [SPA_CONTENT_SECURITY_POLICY] (the operations module logs it). */
        const val CSP_REPORT_PATH = "/api/v1/csp-reports"

        /**
         * What the built frontend loads: its own scripts, styles, fonts and service worker; `blob:`
         * for document previews (`<object>` PDFs, rendered page images); `data:` images. Report-only
         * until a deploy shows no violation (§7.1 item 9). Violations go to [CSP_REPORT_PATH] with
         * `report-uri`, which every browser posts at once with the page's own cookies (so through
         * Access). Not `report-to` as well: a browser with the Reporting API then ignores `report-uri`
         * (CSP Level 3, 6.5.1) and delivers its batches later, which headless Chrome never did here.
         */
        const val SPA_CONTENT_SECURITY_POLICY =
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; font-src 'self'; " +
                "connect-src 'self'; worker-src 'self' blob:; manifest-src 'self'; object-src blob:; frame-src blob:; " +
                "base-uri 'self'; form-action 'self'; frame-ancestors 'none'; " +
                "report-uri $CSP_REPORT_PATH"
    }
}
