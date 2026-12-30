package hu.gergoimre.selfaccounting.app.operations.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the operations module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [OperationsPermission] is the typed catalogue.
 */
object OperationsAuthorities {
    /** Read the jobs, their runs and the detailed health. */
    const val READ = "accounting:operations:read"

    /** Start a job now. */
    const val RUN = "accounting:operations:run"

    /** Report a Content-Security-Policy violation (the owner's browser does, on its own). */
    const val REPORT_CSP = "accounting:operations:report-csp"
}

/** The operations module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class OperationsPermission(
    override val authority: String,
) : Permission {
    READ(OperationsAuthorities.READ),
    RUN(OperationsAuthorities.RUN),
    REPORT_CSP(OperationsAuthorities.REPORT_CSP),
}

@Configuration
class OperationsPermissions {
    @Bean
    fun operationsPermissionSet(): PermissionSet = PermissionSet(OperationsPermission.entries)
}
