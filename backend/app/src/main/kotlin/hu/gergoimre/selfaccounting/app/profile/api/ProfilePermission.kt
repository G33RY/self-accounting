package hu.gergoimre.selfaccounting.app.profile.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the profile module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [ProfilePermission] is the typed catalogue.
 */
object ProfileAuthorities {
    /** Read the taxpayer profile and its history. */
    const val READ = "accounting:profile:read"

    /** Save a new profile version. */
    const val WRITE = "accounting:profile:write"
}

/** The profile module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class ProfilePermission(
    override val authority: String,
) : Permission {
    READ(ProfileAuthorities.READ),
    WRITE(ProfileAuthorities.WRITE),
}

@Configuration
class ProfilePermissions {
    @Bean
    fun profilePermissionSet(): PermissionSet = PermissionSet(ProfilePermission.entries)
}
