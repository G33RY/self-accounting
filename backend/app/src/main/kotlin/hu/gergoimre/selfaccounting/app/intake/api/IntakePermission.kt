package hu.gergoimre.selfaccounting.app.intake.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the intake module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [IntakePermission] is the typed catalogue.
 */
object IntakeAuthorities {
    /** Deliver a received e-mail (the e-mail Worker only). */
    const val SUBMIT = "accounting:intake:submit"
}

/** The intake module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class IntakePermission(
    override val authority: String,
) : Permission {
    SUBMIT(IntakeAuthorities.SUBMIT),
}

@Configuration
class IntakePermissions {
    @Bean
    fun intakePermissionSet(): PermissionSet = PermissionSet(IntakePermission.entries)
}
