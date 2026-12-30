package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the invoice module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [InvoicePermission] is the typed catalogue.
 */
object InvoiceAuthorities {
    /** Read invoices, their checks and proposals. */
    const val READ = "accounting:invoice:read"

    /** Correct, confirm and accept a proposal for an invoice. */
    const val WRITE = "accounting:invoice:write"
}

/** The invoice module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class InvoicePermission(
    override val authority: String,
) : Permission {
    READ(InvoiceAuthorities.READ),
    WRITE(InvoiceAuthorities.WRITE),
}

@Configuration
class InvoicePermissions {
    @Bean
    fun invoicePermissionSet(): PermissionSet = PermissionSet(InvoicePermission.entries)
}
