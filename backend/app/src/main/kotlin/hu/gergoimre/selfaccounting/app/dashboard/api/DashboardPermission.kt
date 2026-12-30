package hu.gergoimre.selfaccounting.app.dashboard.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the dashboard module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [DashboardPermission] is the typed catalogue.
 */
object DashboardAuthorities {
    /** Read the dashboard and the obligations. */
    const val READ = "accounting:dashboard:read"
}

/** The dashboard module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class DashboardPermission(
    override val authority: String,
) : Permission {
    READ(DashboardAuthorities.READ),
}

@Configuration
class DashboardPermissions {
    @Bean
    fun dashboardPermissionSet(): PermissionSet = PermissionSet(DashboardPermission.entries)
}
