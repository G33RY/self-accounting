package hu.gergoimre.selfaccounting.app.extraction.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the extraction module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [ExtractionPermission] is the typed catalogue.
 */
object ExtractionAuthorities {
    /** Have Claude read an invoice's document again. */
    const val RUN = "accounting:extraction:run"
}

/** The extraction module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class ExtractionPermission(
    override val authority: String,
) : Permission {
    RUN(ExtractionAuthorities.RUN),
}

@Configuration
class ExtractionPermissions {
    @Bean
    fun extractionPermissionSet(): PermissionSet = PermissionSet(ExtractionPermission.entries)
}
