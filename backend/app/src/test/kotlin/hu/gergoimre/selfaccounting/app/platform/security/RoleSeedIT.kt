package hu.gergoimre.selfaccounting.app.platform.security

import hu.gergoimre.platform.security.authz.PermissionRegistry
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.intake.api.IntakeAuthorities
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/** R__seed_roles.sql against the modules' catalogues (docs/spring-platform-adoption.md §4.2). */
class RoleSeedIT : IntegrationTest() {
    @Autowired
    lateinit var registry: PermissionRegistry

    private fun authorities(role: String): List<String> =
        jdbc
            .sql("select authority from role_permissions where role_name = :role")
            .param("role", role)
            .query(String::class.java)
            .list()
            .filterNotNull()

    @Test
    fun `the owner holds every declared authority except delivering mail`() {
        authorities(JdbcPrincipalDirectory.OWNER_ROLE) shouldContainExactlyInAnyOrder registry.known.keys - IntakeAuthorities.SUBMIT
    }

    @Test
    fun `the e-mail Worker holds only delivering mail`() {
        authorities(JdbcPrincipalDirectory.INTAKE_ROLE) shouldContainExactlyInAnyOrder listOf(IntakeAuthorities.SUBMIT)
    }

    @Test
    fun `the configured service client is the only one, with the Worker's role`() {
        jdbc
            .sql("select client_id || ':' || role_name from service_clients join service_client_roles using (client_id)")
            .query(String::class.java)
            .list() shouldContainExactlyInAnyOrder listOf("$TEST_INTAKE_CLIENT:${JdbcPrincipalDirectory.INTAKE_ROLE}")
    }
}
