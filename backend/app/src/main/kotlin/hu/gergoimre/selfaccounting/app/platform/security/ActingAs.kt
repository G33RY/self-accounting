package hu.gergoimre.selfaccounting.app.platform.security

import hu.gergoimre.platform.core.security.AppPrincipal
import hu.gergoimre.platform.security.edge.AppAuthentication
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Runs [block] as [principal], for a caller that does not come through HTTP (the Telegram chat,
 * docs/spring-platform-adoption.md §4.2): the same `Actor.current()` and authorities as a request,
 * and the previous context afterwards.
 */
fun <T> actingAs(
    principal: AppPrincipal,
    block: () -> T,
): T {
    val previous = SecurityContextHolder.getContext()
    val context = SecurityContextHolder.createEmptyContext()
    context.authentication = AppAuthentication(principal)
    SecurityContextHolder.setContext(context)
    try {
        return block()
    } finally {
        SecurityContextHolder.setContext(previous)
    }
}
