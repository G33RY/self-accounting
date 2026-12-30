package hu.gergoimre.selfaccounting.app.bank.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the bank module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [BankPermission] is the typed catalogue.
 */
object BankAuthorities {
    /** Read bank accounts, statements and transactions. */
    const val READ = "accounting:bank:read"

    /** Import a bank statement. */
    const val IMPORT = "accounting:bank:import"

    /** Categorise a bank transaction. */
    const val WRITE = "accounting:bank:write"
}

/** The bank module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class BankPermission(
    override val authority: String,
) : Permission {
    READ(BankAuthorities.READ),
    IMPORT(BankAuthorities.IMPORT),
    WRITE(BankAuthorities.WRITE),
}

@Configuration
class BankPermissions {
    @Bean
    fun bankPermissionSet(): PermissionSet = PermissionSet(BankPermission.entries)
}
