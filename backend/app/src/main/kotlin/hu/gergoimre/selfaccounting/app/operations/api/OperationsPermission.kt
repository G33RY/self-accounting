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
}

/** The operations module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class OperationsPermission(
    override val authority: String,
) : Permission {
    READ(OperationsAuthorities.READ),
    RUN(OperationsAuthorities.RUN),
}

@Configuration
class OperationsPermissions {
    @Bean
    fun operationsPermissionSet(): PermissionSet = PermissionSet(OperationsPermission.entries)
}
