package hu.gergoimre.selfaccounting.app

import hu.gergoimre.platform.observability.test.MutableClock
import hu.gergoimre.platform.observability.time.PlatformClockProperties
import hu.gergoimre.platform.security.edge.LocalTokenMinter
import hu.gergoimre.selfaccounting.app.bank.api.BankAccounts
import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.jobs.JobDispatcher
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRunId
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRunner
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.app.settings.internal.SettingsRepository
import org.awaitility.Awaitility
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.MountableFile
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * Base for tests against a real Postgres (Testcontainers, one container for the whole run) with the
 * full Spring context: local file storage, the local edge's signed tokens instead of Access (every
 * [mockMvc] request is the owner, [TEST_OWNER], unless it sends its own `Authorization`), no
 * Telegram, no schedulers, and "today" fixed at [TODAY] in Budapest. The database has production's roles: the app runs as app_rw and Flyway
 * migrates at start as app_owner. Every test starts from empty tables and with the [clock] back at
 * [TODAY]; a test may move it.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(IntegrationTest.TestClock::class, IntegrationTest.OwnerToken::class)
open class IntegrationTest {
    @Autowired
    protected lateinit var mockMvc: MockMvc

    @Autowired
    protected lateinit var context: WebApplicationContext

    /** Issues the local edge's tokens, in the claim shapes Cloudflare Access uses. */
    @Autowired
    protected lateinit var tokens: LocalTokenMinter

    /** A MockMvc that sends no token unless a request adds one, through the same security filters. */
    protected val anonymous: MockMvc by lazy {
        MockMvcBuilders.webAppContextSetup(context).apply<DefaultMockMvcBuilder>(SecurityMockMvcConfigurers.springSecurity()).build()
    }

    /** The `Authorization` value of a person Access let in. */
    protected fun personToken(email: String = TEST_OWNER): String = bearer(tokens.mintForHuman(email, TOKEN_LIFETIME))

    /** The `Authorization` value of an Access service token. */
    protected fun serviceToken(clientId: String = TEST_INTAKE_CLIENT): String = bearer(tokens.mintForService(clientId, TOKEN_LIFETIME))

    @Autowired
    protected lateinit var jdbc: JdbcClient

    @Autowired
    protected lateinit var json: Json

    /** MNB is never called from tests: it answers no rates unless a test stubs it. */
    @MockitoBean
    protected lateinit var mnb: MnbClient

    /** The app's only clock in tests, in the configured zone (platform.clock.zone). */
    @Autowired
    protected lateinit var clock: MutableClock

    @Autowired
    protected lateinit var bankAccounts: BankAccounts

    @Autowired
    protected lateinit var settings: SettingsRepository

    @Autowired
    protected lateinit var dispatcher: JobDispatcher

    @Autowired
    protected lateinit var jobRunner: JobRunner

    /** Waits for the run a 202 answer started (`{"runId": …}`); its outcome. */
    protected fun awaitRun(started: ResultActionsDsl): RunOutcome {
        val body = started.andReturn().response.contentAsString
        val runId = JobRunId(UUID.fromString(Regex("\"runId\"\\s*:\\s*\"([^\"]+)\"").find(body)!!.groupValues[1]))
        return jobRunner.await(runId)!!
    }

    /** One scheduler tick at the [clock]'s time, waiting for every run it started; their outcomes by job. */
    protected fun tick(): Map<String, RunOutcome> =
        dispatcher.tick().associate { run ->
            jdbc
                .sql(
                    "select job from job_run where id = :id",
                ).param("id", run.runId.value)
                .query(String::class.java)
                .optional()
                .orElse("?") to
                run.await()
        }

    /** Waits until every event listener has finished: no publication left incomplete. */
    protected fun awaitListeners() {
        // Checked at once and then often: Awaitility's defaults (first check after 100 ms, then every
        // 100 ms) put a fixed pause into every settle(), though most actions have finished already.
        Awaitility
            .await()
            .pollDelay(Duration.ZERO)
            .pollInterval(Duration.ofMillis(LISTENER_POLL_MILLIS))
            .atMost(Duration.ofSeconds(LISTENER_WAIT_SECONDS))
            .until {
                count("event_publication", "completion_date is null") ==
                    0
            }
    }

    /**
     * Lets an action's follow-ups happen, as the running app would within a tick: the listeners
     * finish, then the jobs they requested run (a profile save recalculates the returns).
     */
    protected fun settle(): Map<String, RunOutcome> {
        val runs = mutableMapOf<String, RunOutcome>()
        repeat(MAX_SETTLE_ROUNDS) {
            awaitListeners()
            val ticked = tick()
            if (ticked.isEmpty()) return runs
            runs += ticked
        }
        error("Jobs were still being requested after $MAX_SETTLE_ROUNDS ticks: $runs")
    }

    @BeforeEach
    fun cleanDatabase() {
        clock.fixedAt(TODAY.toInstant())
        truncateAllTables()
        bankAccounts.seed()
        // Every period is the app's unless a test says otherwise (ManagedFromIT).
        settings.setManagedFrom(LocalDate.of(2020, 1, 1))
    }

    /** The first configured bank account (`app.bank-accounts`), the one statements are imported into. */
    protected fun firstBankAccount(): String =
        bankAccounts
            .list()
            .first()
            .id
            .toString()

    protected fun count(
        table: String,
        where: String = "true",
    ): Int = jdbc.sql("select count(*) from $table where $where").query(Int::class.java).single()

    /**
     * Every MockMvc request carries the owner's token unless it sends its own `Authorization`. Minted
     * once, valid for years: the decoder checks expiry against the real time, while tests fix "today"
     * in the past.
     */
    @TestConfiguration
    class OwnerToken {
        @Bean
        fun ownerTokenByDefault(minter: LocalTokenMinter) =
            MockMvcBuilderCustomizer { builder ->
                // Boot's MockMvc auto-configuration always builds a DefaultMockMvcBuilder.
                (builder as DefaultMockMvcBuilder).defaultRequest<DefaultMockMvcBuilder>(
                    MockMvcRequestBuilders
                        .get(
                            "/",
                        ).header(HttpHeaders.AUTHORIZATION, bearer(minter.mintForHuman(TEST_OWNER, TOKEN_LIFETIME))),
                )
            }
    }

    /** Replaces the platform's system clock: it backs off when the context already has a Clock. */
    @TestConfiguration
    class TestClock {
        @Bean
        fun mutableClock(properties: PlatformClockProperties): MutableClock = MutableClock(Clock.system(properties.zone))
    }

    companion object {
        /** The zone test fixtures are written in; ClockZoneTest proves the app's clock uses it. */
        val BUDAPEST: ZoneId = ZoneId.of("Europe/Budapest")

        val TODAY: ZonedDateTime = ZonedDateTime.of(2026, 12, 27, 10, 0, 0, 0, BUDAPEST)

        /** The owner's Access e-mail in tests, which the audit log records as the actor. */
        const val TEST_OWNER = "owner@example.test"

        /** The e-mail Worker's service client id in tests (application-test.yaml). */
        const val TEST_INTAKE_CLIENT = "intake.test"

        val TOKEN_LIFETIME: Duration = Duration.ofDays(3650)

        fun bearer(token: String) = "Bearer $token"

        const val OWNER_PASSWORD = "owner-secret"
        const val APP_PASSWORD = "app-secret"

        /** Production's Postgres (deploy/docker-compose.yml); PostgresImageTest keeps them equal. */
        const val POSTGRES_IMAGE = "postgres:18-alpine3.25"

        @JvmStatic
        val postgres: PostgreSQLContainer =
            PostgreSQLContainer(POSTGRES_IMAGE)
                .withCopyFileToContainer(
                    MountableFile.forHostPath(System.getProperty("db.rolesScript"), EXECUTABLE),
                    "/docker-entrypoint-initdb.d/10-roles.sh",
                ).withEnv("DB_OWNER_PASSWORD", OWNER_PASSWORD)
                .withEnv("DB_APP_PASSWORD", APP_PASSWORD)
                .apply { start() }

        /** The schema owner, for what the app's own login may not do (truncating every table). */
        val ownerJdbc: JdbcClient =
            JdbcClient.create(DriverManagerDataSource(postgres.jdbcUrl, "app_owner", OWNER_PASSWORD))

        private const val EXECUTABLE = 493 // 0755
        private const val LISTENER_WAIT_SECONDS = 10L
        private const val LISTENER_POLL_MILLIS = 10L
        private const val MAX_SETTLE_ROUNDS = 5

        private val storageDir = Files.createTempDirectory("self-accounting-test-storage")

        private val KEPT_TABLES =
            listOf(
                "flyway_schema_history",
                "platform_web_schema_history",
                "platform_security_schema_history",
                "roles",
                "role_permissions",
                "user_roles",
                "service_clients",
                "service_client_roles",
            )

        /**
         * Every table the migrations made, so a new one starts empty without being listed here; not
         * the migration histories, which say the schema is there, nor what the migrate step writes
         * (the roles of R__seed_roles.sql, the provisioned service client).
         */
        fun truncateAllTables() {
            val kept = KEPT_TABLES.joinToString { "'$it'" }
            val tables =
                ownerJdbc
                    .sql("select tablename from pg_tables where schemaname = current_schema() and tablename not in ($kept)")
                    .query(String::class.java)
                    .list()
            ownerJdbc.sql("truncate table ${tables.joinToString()} cascade").update()
        }

        /** The shared Postgres and the test storage directory, for every Spring test. */
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username") { "app_rw" }
            registry.add("spring.datasource.password") { APP_PASSWORD }
            registry.add("spring.flyway.user") { "app_owner" }
            registry.add("spring.flyway.password") { OWNER_PASSWORD }
            registry.add("app.migrate-at-boot") { "true" }
            registry.add("app.storage.local-dir") { storageDir.toString() }
            // Spring keeps every distinct test context alive, each with its own pool, against one
            // Postgres (100 connections): small pools keep the whole run under that limit.
            registry.add("spring.datasource.hikari.maximum-pool-size") { "5" }
            registry.add("spring.datasource.hikari.minimum-idle") { "1" }
        }
    }
}

/**
 * A fresh Idempotency-Key, as the frontend sends one per user intent on every POST
 * (docs/spring-platform-adoption.md §4.3).
 */
fun MockHttpServletRequestDsl.idempotencyKey() {
    header("Idempotency-Key", UUID.randomUUID().toString())
}

/** The `If-Match` of a conditional write (D6, §4.4): the ETag of the version it is based on. */
fun MockHttpServletRequestDsl.ifMatch(etag: String) {
    header("If-Match", etag)
}

/** The ETag `GET [url]` answers with now, for a write that follows it as the frontend does. */
fun MockMvc.currentETag(url: String): String = checkNotNull(get(url).andReturn().response.getHeader("ETag")) { "GET $url sent no ETag" }
