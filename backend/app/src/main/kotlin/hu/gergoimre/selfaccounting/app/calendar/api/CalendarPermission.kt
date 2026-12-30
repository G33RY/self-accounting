package hu.gergoimre.selfaccounting.app.calendar.api

import hu.gergoimre.platform.core.security.Permission
import hu.gergoimre.platform.security.authz.PermissionSet
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * The authorities of the calendar module's endpoints (docs/spring-platform-adoption.md §4.2). Constants,
 * because `@HasAuthority` takes a constant string; [CalendarPermission] is the typed catalogue.
 */
object CalendarAuthorities {
    /** Mark an obligation done by hand, or undo it. */
    const val OBLIGATION_WRITE = "accounting:obligation:write"
}

/** The calendar module's permission catalogue, checked by platform-security's `PermissionRegistry` at start. */
enum class CalendarPermission(
    override val authority: String,
) : Permission {
    OBLIGATION_WRITE(CalendarAuthorities.OBLIGATION_WRITE),
}

@Configuration
class CalendarPermissions {
    @Bean
    fun calendarPermissionSet(): PermissionSet = PermissionSet(CalendarPermission.entries)
}
