package hu.gergoimre.selfaccounting.app.nav.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the nav module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [NavPermission] is the typed catalogue.
 */
object NavAuthorities {
    /** Start the NAV invoice sync. */
    const val SYNC = "accounting:nav:sync"
}

/** The nav module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class NavPermission(
    override val authority: String,
) : Permission {
    SYNC(NavAuthorities.SYNC),
}

@Configuration
class NavPermissions {
    @Bean
    fun navPermissionSet(): PermissionSet = PermissionSet(NavPermission.entries)
}
