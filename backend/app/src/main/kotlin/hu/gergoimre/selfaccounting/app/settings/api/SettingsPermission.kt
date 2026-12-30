package hu.gergoimre.selfaccounting.app.settings.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the settings module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [SettingsPermission] is the typed catalogue.
 */
object SettingsAuthorities {
    /** Read the settings. */
    const val READ = "accounting:settings:read"

    /** Change the settings. */
    const val WRITE = "accounting:settings:write"
}

/** The settings module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class SettingsPermission(
    override val authority: String,
) : Permission {
    READ(SettingsAuthorities.READ),
    WRITE(SettingsAuthorities.WRITE),
}

@Configuration
class SettingsPermissions {
    @Bean
    fun settingsPermissionSet(): PermissionSet = PermissionSet(SettingsPermission.entries)
}
