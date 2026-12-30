package hu.gergoimre.selfaccounting.app.database

import hu.gergoimre.selfaccounting.app.App
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.fx.internal.FxStartup
import hu.gergoimre.selfaccounting.app.platform.jobs.SchedulingConfiguration
import hu.gergoimre.selfaccounting.app.platform.jobs.StartupJobs
import hu.gergoimre.selfaccounting.app.platform.security.DevTokenController
import hu.gergoimre.selfaccounting.app.settings.internal.ManagedFromStartup
import hu.gergoimre.selfaccounting.app.telegram.api.TelegramPoller
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.flywaydb.core.api.exception.FlywayValidateException
import org.junit.jupiter.api.Test
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.nio.file.Files
import java.util.Base64
import java.util.UUID

/**
 * The deploy's order on a fresh database (docs/deploy.md): the migrate-only run as app_owner, then
 * the serving app as app_rw, which only validates. Each case boots the real app on its own database
 * in the shared container.
 */
class DeploySequenceIT {
    private val postgres = IntegrationTest.postgres

    private fun freshDatabase(): String {
        val name = "deploy_${UUID.randomUUID().toString().replace("-", "")}"
        superuser().sql("create database $name owner app_owner").update()
        return name
    }

    private fun superuser() = JdbcClient.create(DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password))

    private fun url(database: String) = "jdbc:postgresql://${postgres.host}:${postgres.getMappedPort(PORT)}/$database"

    private fun boot(
        database: String,
        user: String,
        password: String,
        vararg properties: String,
    ): ConfigurableApplicationContext =
        // As command-line arguments, the way the deploy passes them: they win over application.yaml.
        SpringApplicationBuilder(App::class.java)
            .web(WebApplicationType.NONE)
            .run(
                *listOf(
                    "spring.datasource.url=${url(database)}",
                    "spring.datasource.username=$user",
                    "spring.datasource.password=$password",
                    "app.storage.kind=local",
                    "app.storage.local-dir=${Files.createTempDirectory("self-accounting-deploy")}",
                    // As the deploy's environment gives them (deploy/docker-compose.yml).
                    "app.access.service-client-id=intake.deploy",
                    "platform.security.access.team-domain=team.cloudflareaccess.com",
                    "platform.security.access.aud-tag=deploy-aud",
                    "app.telegram.bot-token=",
                    "app.anthropic.api-key=",
                    "app.paging.cursor-key=${Base64.getEncoder().encodeToString(ByteArray(32) { 7 })}",
                    *properties,
                ).map { "--$it" }.toTypedArray(),
            )

    private fun migrateOnly(
        database: String,
        vararg properties: String,
    ): ConfigurableApplicationContext = boot(database, "app_owner", IntegrationTest.OWNER_PASSWORD, "app.migrate-only=true", *properties)

    /** Without a web server here, like every run of this test. */
    private fun serving(
        database: String,
        vararg properties: String,
    ): ConfigurableApplicationContext = boot(database, "app_rw", IntegrationTest.APP_PASSWORD, "app.scheduling.enabled=false", *properties)

    @Test
    fun `the migrate-only run migrates and upserts the bank accounts, and starts no scheduler, poller or start-up job`() {
        val database = freshDatabase()

        migrateOnly(database).use { context ->
            listOf(SchedulingConfiguration::class.java, StartupJobs::class.java, FxStartup::class.java, ManagedFromStartup::class.java)
                .filter { context.getBeanNamesForType(it).isNotEmpty() }
                .shouldBeEmpty()
            context.getBean(TelegramPoller::class.java).isRunning shouldBe false
            val jdbc = context.getBean(JdbcClient::class.java)
            jdbc.sql("select count(*) from bank_account").query(Int::class.java).single() shouldBeGreaterThan 0
            jdbc.sql("select bool_and(success) from flyway_schema_history").query(Boolean::class.java).single() shouldBe true
        }
    }

    @Test
    fun `the migrate-only run works with the local profile too, which has the dev token endpoint`() {
        val database = freshDatabase()

        boot(
            database,
            "app_owner",
            IntegrationTest.OWNER_PASSWORD,
            "spring.profiles.active=local",
            "spring.flyway.user=app_owner",
            "spring.flyway.password=${IntegrationTest.OWNER_PASSWORD}",
            "app.migrate-only=true",
        ).use { context ->
            context.getBeanNamesForType(DevTokenController::class.java).shouldBeEmpty()
            val jdbc = context.getBean(JdbcClient::class.java)
            jdbc.sql("select bool_and(success) from flyway_schema_history").query(Boolean::class.java).single() shouldBe true
        }
    }

    @Test
    fun `after the migrate-only run, the serving app starts as app_rw and only validates`() {
        val database = freshDatabase()
        migrateOnly(database).close()

        serving(database).use { context ->
            val jdbc = context.getBean(JdbcClient::class.java)
            jdbc.sql("select current_user").query(String::class.java).single() shouldBe "app_rw"
            // platform-web's table, made before the app's default grants: the app still keeps its keys there.
            jdbc.sql("delete from idempotency_keys").update() shouldBe 0
        }
    }

    @Test
    fun `a platform migration not yet applied stops the serving app's start`() {
        val database = freshDatabase()

        val failure = shouldThrow<Exception> { serving(database).close() }

        // Both platform schemas are pending on a fresh database; whichever is checked first stops it.
        failure.stackTraceToString() shouldContain Regex("platform-(web|security) schema has 1 pending migration")
    }

    @Test
    fun `an app migration not yet applied stops the serving app's start`() {
        val database = freshDatabase()
        migrateOnly(database).close()
        JdbcClient
            .create(DriverManagerDataSource(url(database), "app_owner", IntegrationTest.OWNER_PASSWORD))
            .sql("delete from flyway_schema_history where installed_rank = (select max(installed_rank) from flyway_schema_history)")
            .update()

        val failure = shouldThrow<Exception> { serving(database).close() }

        generateSequence<Throwable>(failure) { it.cause }.any { it is FlywayValidateException } shouldBe true
        failure.stackTraceToString() shouldContain "not applied"
    }

    @Test
    fun `a bad bank account file stops the migrate-only run and the serving app, naming the file, the account and the field`() {
        val database = freshDatabase()
        val accountNumber = "HU00 1111 2222 3333 4444 5555 6666"
        val file = Files.createTempFile("bank-accounts", ".json")
        Files.writeString(
            file,
            """{ "accounts": [ { "code": "binx-huf", "bank": "BinX", "name": "BinX e-pénz", "currency": "EUR",""" +
                """ "iban": "$accountNumber", "statements": "QUARTERLY" } ] }""",
        )

        val migrate = shouldThrow<Exception> { migrateOnly(database, "app.bank-accounts-file=$file").close() }
        migrateOnly(database).close()
        val serve = shouldThrow<Exception> { serving(database, "app.bank-accounts-file=$file").close() }

        for (failure in listOf(migrate, serve)) {
            val reason = generateSequence<Throwable>(failure) { it.cause }.last().message.orEmpty()
            reason shouldContain "BANK_ACCOUNTS_FILE $file: account 'binx-huf': currency"
            reason shouldNotContain accountNumber
        }
    }

    companion object {
        private const val PORT = 5432
    }
}
