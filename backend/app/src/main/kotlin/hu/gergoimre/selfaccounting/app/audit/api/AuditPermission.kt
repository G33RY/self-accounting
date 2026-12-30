package hu.gergoimre.selfaccounting.app.audit.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the audit module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [AuditPermission] is the typed catalogue.
 */
object AuditAuthorities {
    /** Read the audit log. */
    const val READ = "accounting:audit:read"
}

/** The audit module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class AuditPermission(
    override val authority: String,
) : Permission {
    READ(AuditAuthorities.READ),
}

@Configuration
class AuditPermissions {
    @Bean
    fun auditPermissionSet(): PermissionSet = PermissionSet(AuditPermission.entries)
}
