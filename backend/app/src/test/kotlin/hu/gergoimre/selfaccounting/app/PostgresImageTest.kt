package hu.gergoimre.selfaccounting.app

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.yaml.snakeyaml.Yaml
import java.io.File

/** Tests and local databases run the Postgres production runs, so a test never passes on a server the app does not use. */
class PostgresImageTest {
    @Test
    fun `production runs postgres 18`() {
        serviceImages("compose.production")["db"] shouldBe PRODUCTION_IMAGE
    }

    @Test
    fun `the integration tests start the production image`() {
        IntegrationTest.POSTGRES_IMAGE shouldBe PRODUCTION_IMAGE
    }

    @Test
    fun `the local and codegen databases use the production image`() {
        serviceImages("compose.local") shouldBe mapOf("db" to PRODUCTION_IMAGE, "codegen" to PRODUCTION_IMAGE)
    }

    private fun serviceImages(fileProperty: String): Map<String, String> {
        val compose = Yaml().load<Map<String, Any?>>(File(System.getProperty(fileProperty)).readText())
        val services = compose["services"] as Map<*, *>
        return services
            .mapNotNull { (name, service) ->
                val image = (service as Map<*, *>)["image"] as String?
                image?.takeIf { it.startsWith("postgres:") }?.let { name as String to it }
            }.toMap()
    }

    private companion object {
        /** The owner's choice (2026-12-30): "Match live: 18". */
        const val PRODUCTION_IMAGE = "postgres:18-alpine3.25"
    }
}
