package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the partner module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [PartnerPermission] is the typed catalogue.
 */
object PartnerAuthorities {
    /** Read partners, their decisions and analytics. */
    const val READ = "accounting:partner:read"

    /** Create, change, merge and split partners and their decisions. */
    const val WRITE = "accounting:partner:write"
}

/** The partner module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class PartnerPermission(
    override val authority: String,
) : Permission {
    READ(PartnerAuthorities.READ),
    WRITE(PartnerAuthorities.WRITE),
}

@Configuration
class PartnerPermissions {
    @Bean
    fun partnerPermissionSet(): PermissionSet = PermissionSet(PartnerPermission.entries)
}
