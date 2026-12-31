package hu.gergoimre.selfaccounting.app.asset.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the asset module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [AssetPermission] is the typed catalogue.
 */
object AssetAuthorities {
    /** Read the asset register. */
    const val READ = "accounting:asset:read"

    /** Create, change and delete assets and their invoice lines. */
    const val WRITE = "accounting:asset:write"
}

/** The asset module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class AssetPermission(
    override val authority: String,
) : Permission {
    READ(AssetAuthorities.READ),
    WRITE(AssetAuthorities.WRITE),
}

@Configuration
class AssetPermissions {
    @Bean
    fun assetPermissionSet(): PermissionSet = PermissionSet(AssetPermission.entries)
}
