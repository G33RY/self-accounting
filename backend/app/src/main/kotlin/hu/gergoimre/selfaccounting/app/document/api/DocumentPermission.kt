package hu.gergoimre.selfaccounting.app.document.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the document module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [DocumentPermission] is the typed catalogue.
 */
object DocumentAuthorities {
    /** List and download documents. */
    const val READ = "accounting:document:read"

    /** Upload documents. */
    const val UPLOAD = "accounting:document:upload"
}

/** The document module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class DocumentPermission(
    override val authority: String,
) : Permission {
    READ(DocumentAuthorities.READ),
    UPLOAD(DocumentAuthorities.UPLOAD),
}

@Configuration
class DocumentPermissions {
    @Bean
    fun documentPermissionSet(): PermissionSet = PermissionSet(DocumentPermission.entries)
}
