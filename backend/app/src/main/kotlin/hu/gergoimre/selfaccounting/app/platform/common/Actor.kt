package hu.gergoimre.selfaccounting.app.platform.common

import hu.gergoimre.platform.core.security.AppPrincipal
import org.springframework.security.core.context.SecurityContextHolder

/** Who is acting, for the audit log and approvals: the caller platform-security resolved, or a fixed name for internal callers. */
object Actor {
    const val SYSTEM = "system"

    /** Telegram buttons act as `telegram:<chatId>`. */
    const val TELEGRAM_PREFIX = "telegram:"

    /** The switchover date applied from the server's `MANAGED_FROM` at start-up. */
    const val MANAGED_FROM_ENV = "env:MANAGED_FROM"

    /** The owner decisions file, as `seed:owner-decisions v<version>`. */
    const val OWNER_DECISIONS_PREFIX = "seed:owner-decisions v"

    /**
     * The authenticated caller's subject: the owner's Access e-mail, a service client's id, or
     * `telegram:<chatId>`. Every endpoint that records an actor requires authentication, so a missing
     * caller is a bug, not an anonymous user.
     */
    fun current(): String {
        val principal = SecurityContextHolder.getContext().authentication?.principal
        check(principal is AppPrincipal) { "No authenticated caller: the request reached an endpoint that records an actor without one" }
        return principal.subject
    }
}
