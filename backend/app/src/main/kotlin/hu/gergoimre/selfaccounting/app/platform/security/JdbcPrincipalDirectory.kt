package hu.gergoimre.selfaccounting.app.platform.security

import hu.gergoimre.platform.core.security.AppPrincipal
import hu.gergoimre.platform.core.security.PrincipalKind
import hu.gergoimre.platform.security.edge.PrincipalDirectory
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.ROLE_PERMISSIONS
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.SERVICE_CLIENTS
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.SERVICE_CLIENT_ROLES
import org.jooq.DSLContext
import org.springframework.stereotype.Component

/**
 * Who a caller Cloudflare Access let in is (docs/spring-platform-adoption.md §4.2, D2). Any person
 * Access admits is the owner: the Access application's policy (the owner's e-mail only) is the gate,
 * so the app keeps no user list. A service token is known only when `service_clients` holds its
 * client id, enabled; any other is refused (401).
 */
@Component
class JdbcPrincipalDirectory(
    private val dsl: DSLContext,
) : PrincipalDirectory {
    override fun findHumanByEmail(email: String): AppPrincipal = owner(email, PrincipalKind.HUMAN)

    override fun findServiceClient(clientId: String): AppPrincipal? {
        val enabled =
            dsl.fetchExists(SERVICE_CLIENTS, SERVICE_CLIENTS.CLIENT_ID.eq(clientId).and(SERVICE_CLIENTS.ENABLED.isTrue))
        if (!enabled) return null
        val authorities =
            dsl
                .selectDistinct(ROLE_PERMISSIONS.AUTHORITY)
                .from(SERVICE_CLIENT_ROLES)
                .join(ROLE_PERMISSIONS)
                .on(ROLE_PERMISSIONS.ROLE_NAME.eq(SERVICE_CLIENT_ROLES.ROLE_NAME))
                .where(SERVICE_CLIENT_ROLES.CLIENT_ID.eq(clientId))
                .fetch(ROLE_PERMISSIONS.AUTHORITY)
                .filterNotNull()
                .toSet()
        return AppPrincipal(subject = clientId, kind = PrincipalKind.SERVICE, authorities = authorities)
    }

    /** A caller acting as the owner, with the owner role's authorities: a person, or the owner's Telegram chat. */
    fun owner(
        subject: String,
        kind: PrincipalKind,
    ): AppPrincipal {
        val authorities =
            dsl
                .select(ROLE_PERMISSIONS.AUTHORITY)
                .from(ROLE_PERMISSIONS)
                .where(ROLE_PERMISSIONS.ROLE_NAME.eq(OWNER_ROLE))
                .fetch(ROLE_PERMISSIONS.AUTHORITY)
                .filterNotNull()
                .toSet()
        return AppPrincipal(subject = subject, kind = kind, authorities = authorities)
    }

    companion object {
        /** The roles R__seed_roles.sql seeds. */
        const val OWNER_ROLE = "owner"
        const val INTAKE_ROLE = "intake-edge"
    }
}
