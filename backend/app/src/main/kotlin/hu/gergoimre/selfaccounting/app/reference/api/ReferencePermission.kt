package hu.gergoimre.selfaccounting.app.reference.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the reference module's endpoints (docs/spring-platform-adoption.md §4.2).
 * Constants, because `@HasAuthority` takes a constant string; [ReferencePermission] is the typed catalogue.
 */
object ReferenceAuthorities {
    /** Read the fixed lists the forms choose from. */
    const val READ = "accounting:reference:read"
}

/** The reference module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class ReferencePermission(
    override val authority: String,
) : Permission {
    READ(ReferenceAuthorities.READ),
}

@Configuration
class ReferencePermissions {
    @Bean
    fun referencePermissionSet(): PermissionSet = PermissionSet(ReferencePermission.entries)
}
