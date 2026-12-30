package hu.gergoimre.selfaccounting.app.fx.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the fx module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [FxPermission] is the typed catalogue.
 */
object FxAuthorities {
    /** Read MNB exchange rates. */
    const val READ = "accounting:fx:read"

    /** Start the MNB rate backfill. */
    const val WRITE = "accounting:fx:write"
}

/** The fx module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class FxPermission(
    override val authority: String,
) : Permission {
    READ(FxAuthorities.READ),
    WRITE(FxAuthorities.WRITE),
}

@Configuration
class FxPermissions {
    @Bean
    fun fxPermissionSet(): PermissionSet = PermissionSet(FxPermission.entries)
}
