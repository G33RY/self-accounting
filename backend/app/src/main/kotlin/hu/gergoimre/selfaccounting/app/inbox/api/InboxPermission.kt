package hu.gergoimre.selfaccounting.app.inbox.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the inbox module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [InboxPermission] is the typed catalogue.
 */
object InboxAuthorities {
    /** Read questions and alerts. */
    const val READ = "accounting:inbox:read"

    /** Answer a question, acknowledge an alert. */
    const val WRITE = "accounting:inbox:write"
}

/** The inbox module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class InboxPermission(
    override val authority: String,
) : Permission {
    READ(InboxAuthorities.READ),
    WRITE(InboxAuthorities.WRITE),
}

@Configuration
class InboxPermissions {
    @Bean
    fun inboxPermissionSet(): PermissionSet = PermissionSet(InboxPermission.entries)
}
