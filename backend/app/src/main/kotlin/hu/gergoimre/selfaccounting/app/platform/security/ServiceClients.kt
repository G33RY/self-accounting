package hu.gergoimre.selfaccounting.app.platform.security

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.config.ServingOnly
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.SERVICE_CLIENTS
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.SERVICE_CLIENT_ROLES
import org.jooq.DSLContext
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component

/**
 * The one service client, the e-mail Worker's Access service token (ACCESS_SERVICE_CLIENT_ID), with
 * the `intake-edge` role (docs/spring-platform-adoption.md §4.2). A migration cannot hold an
 * environment value, so the migrate step writes it as the schema owner; the serving app, which may
 * only read it, refuses to start when it is missing.
 */
object ServiceClients {
    private const val DESCRIPTION = "The e-mail Worker (Cloudflare Access service token)"

    /** Makes [clientId] the only service client, enabled, with the intake role. [owner] has the schema owner's login. */
    fun provision(
        owner: DSLContext,
        clientId: String,
    ) {
        require(clientId.isNotBlank()) { "ACCESS_SERVICE_CLIENT_ID (app.access.service-client-id) must be set" }
        owner.transaction { tx ->
            val dsl = tx.dsl()
            dsl.deleteFrom(SERVICE_CLIENTS).where(SERVICE_CLIENTS.CLIENT_ID.ne(clientId)).execute()
            dsl
                .insertInto(SERVICE_CLIENTS)
                .set(SERVICE_CLIENTS.CLIENT_ID, clientId)
                .set(SERVICE_CLIENTS.DESCRIPTION, DESCRIPTION)
                .set(SERVICE_CLIENTS.ENABLED, true)
                .onConflict(SERVICE_CLIENTS.CLIENT_ID)
                .doUpdate()
                .set(SERVICE_CLIENTS.DESCRIPTION, DESCRIPTION)
                .set(SERVICE_CLIENTS.ENABLED, true)
                .execute()
            dsl.deleteFrom(SERVICE_CLIENT_ROLES).where(SERVICE_CLIENT_ROLES.CLIENT_ID.eq(clientId)).execute()
            dsl
                .insertInto(SERVICE_CLIENT_ROLES)
                .set(SERVICE_CLIENT_ROLES.CLIENT_ID, clientId)
                .set(SERVICE_CLIENT_ROLES.ROLE_NAME, JdbcPrincipalDirectory.INTAKE_ROLE)
                .execute()
        }
    }
}

/** Stops the start, before the app is ready, when the configured service client was never provisioned. */
@Component
@ServingOnly
class ServiceClientCheck(
    private val dsl: DSLContext,
    private val props: AppProperties,
) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        val clientId = props.access.serviceClientId
        val provisioned =
            clientId.isNotBlank() &&
                dsl.fetchExists(SERVICE_CLIENTS, SERVICE_CLIENTS.CLIENT_ID.eq(clientId).and(SERVICE_CLIENTS.ENABLED.isTrue))
        check(provisioned) {
            "No enabled service client '$clientId' (ACCESS_SERVICE_CLIENT_ID): run the migrate step first (docs/deploy.md)"
        }
    }
}
