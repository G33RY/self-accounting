package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the filing module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [FilingPermission] is the typed catalogue.
 */
object FilingAuthorities {
    /** Read filings, guides, the ÁNYK XML and the shadow comparison. */
    const val READ = "accounting:filing:read"

    /** Recalculate, match payments, record the HIPA advance and the accountant's figures. */
    const val WRITE = "accounting:filing:write"

    /** Approve a filing. */
    const val APPROVE = "accounting:filing:approve"

    /** Record a filing as submitted, its result and its payment. */
    const val SUBMIT = "accounting:filing:submit"

    /** File a prepared return with NAV over eÁFA M2M (the owner's submit command); the owner alone holds it. */
    const val NAV_SUBMIT = "accounting:filing:nav-submit"
}

/** The filing module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class FilingPermission(
    override val authority: String,
) : Permission {
    READ(FilingAuthorities.READ),
    WRITE(FilingAuthorities.WRITE),
    APPROVE(FilingAuthorities.APPROVE),
    SUBMIT(FilingAuthorities.SUBMIT),
    NAV_SUBMIT(FilingAuthorities.NAV_SUBMIT),
}

@Configuration
class FilingPermissions {
    @Bean
    fun filingPermissionSet(): PermissionSet = PermissionSet(FilingPermission.entries)
}
