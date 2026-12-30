package hu.gergoimre.selfaccounting.app

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.junit.AnalyzeClasses
import com.tngtech.archunit.junit.ArchTest
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.conditions.ArchConditions
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods
import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.security.test.PlatformSecurityArchRules
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.annotation.Async
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.Year
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.Executors

/** Architecture rules over the production classes of core, nav and app (kotlin-backend-foundation §09). */
@AnalyzeClasses(packages = ["hu.gergoimre.selfaccounting"], importOptions = [ImportOption.DoNotIncludeTests::class])
class ArchitectureTest {
    /**
     * Time comes from the injected [Clock] only, so tests can move it and every date is the Budapest
     * date. The one system clock is spring-platform's `Clock` bean (`platform.clock.zone`).
     */
    @ArchTest
    val noSystemClock: ArchRule =
        noClasses()
            .should(
                FORBIDDEN_CLOCK_CALLS
                    .map { ArchConditions.callMethod(it.owner, it.name, *it.parameters.toTypedArray()) }
                    .reduce { a, b -> a.or(b) },
            ).because("time comes from the injected Clock")

    /** Background work goes through the one scheduler tick and JobRunner (docs/spring-platform-adoption.md §5.1). */
    @ArchTest
    val schedulingOnlyInPlatformJobs: ArchRule =
        noMethods()
            .that()
            .areDeclaredInClassesThat()
            .resideOutsideOfPackage(JOBS_PACKAGE)
            .should()
            .beAnnotatedWith(Scheduled::class.java)
            .because("jobs are ScheduledJob beans run by platform.jobs")

    @ArchTest
    val schedulerConfigurationOnlyInPlatformJobs: ArchRule =
        noClasses()
            .that()
            .resideOutsideOfPackage(JOBS_PACKAGE)
            .should()
            .beAnnotatedWith(EnableScheduling::class.java)
            .orShould()
            .dependOnClassesThat()
            .areAssignableTo(TaskScheduler::class.java)
            .because("the single tick lives in platform.jobs")

    /** §5.1: `@Async` only in the event listeners' AsyncConfiguration. */
    @ArchTest
    val noAsync: ArchRule =
        noClasses()
            .that()
            .doNotHaveSimpleName("AsyncConfiguration")
            .should()
            .beAnnotatedWith(EnableAsync::class.java)
            .orShould()
            .beAnnotatedWith(Async::class.java)
            .because("background work is a job run")

    @ArchTest
    val noAsyncMethods: ArchRule =
        noMethods()
            .should()
            .beAnnotatedWith(Async::class.java)
            .because("background work is a job run")

    /** §5.1: the Telegram long poll is the one hand-made thread. */
    @ArchTest
    val virtualThreadOnlyInTelegramPoller: ArchRule =
        noClasses()
            .that()
            .doNotHaveSimpleName("TelegramPoller")
            .should()
            .callMethod(Thread::class.java, "ofVirtual")
            .orShould()
            .callMethod(Thread::class.java, "ofPlatform")
            .orShould()
            .callMethod(Thread::class.java, "startVirtualThread", Runnable::class.java)
            .because("threads are Boot's task executor's, except the Telegram poller")

    @ArchTest
    val noExecutors: ArchRule =
        noClasses()
            .should()
            .dependOnClassesThat()
            .belongToAnyOf(Executors::class.java)
            .orShould()
            .dependOnClassesThat()
            .haveFullyQualifiedName("kotlin.concurrent.ThreadsKt")
            .because("work runs on Boot's applicationTaskExecutor, which shuts down with the app")

    /** A static method that reads the system clock. */
    data class ClockCall(
        val owner: Class<*>,
        val name: String,
        val parameters: List<Class<*>> = emptyList(),
    ) {
        /** The method as detekt's ForbiddenMethodCall names it. */
        val detektSignature: String get() = "${owner.name}.$name(${parameters.joinToString(", ") { it.name }})"
    }

    /** SQL lives only in a module's internal repositories, written with jOOQ (docs/spring-platform-adoption.md §3.2). */
    @ArchTest
    val noJdbcClient: ArchRule =
        noClasses()
            .that(IN_APP)
            .should()
            .dependOnClassesThat()
            .belongToAnyOf(JdbcClient::class.java, JdbcTemplate::class.java, NamedParameterJdbcTemplate::class.java)
            .because("queries are jOOQ in internal repositories")

    @ArchTest
    val jooqOnlyInRepositories: ArchRule =
        noClasses()
            .that(IN_APP.and(DescribedPredicate.not(INTERNAL_REPOSITORY)))
            .and()
            .resideOutsideOfPackage(PLATFORM_PACKAGE)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("org.jooq..", GENERATED_JOOQ_PACKAGE)
            .because("only a module's internal *Repository classes, and platform, touch the database")

    @ArchTest
    val controllersUseNoRepositories: ArchRule =
        noClasses()
            .that()
            .areAnnotatedWith(RestController::class.java)
            .should()
            .dependOnClassesThat(REPOSITORY)
            .because("controllers call a module's services, which own the transactions")

    /** A retried POST must not repeat its effect (docs/spring-platform-adoption.md §4.3). */
    @ArchTest
    val everyPostNeedsAnIdempotencyKey: ArchRule =
        methods()
            .that()
            .areAnnotatedWith(PostMapping::class.java)
            .and(DescribedPredicate.not(SENT_BY_THE_BROWSER))
            .should()
            .beAnnotatedWith(RequiresIdempotencyKey::class.java)
            .because("the client sends one Idempotency-Key per intent and may retry with it")

    /**
     * Every endpoint names the authority it needs (docs/spring-platform-adoption.md §4.2, row 10 (i));
     * platform-security's PermissionRegistry checks at start that a catalogue declares it. The public
     * endpoints are the listed exceptions.
     */
    @ArchTest
    val everyEndpointNeedsAnAuthority: ArchRule =
        methods()
            .that()
            .areDeclaredInClassesThat()
            .areAnnotatedWith(RestController::class.java)
            .and(HANDLER)
            .and(DescribedPredicate.not(PUBLIC_ENDPOINT))
            .should()
            .beAnnotatedWith(HasAuthority::class.java)
            .because("a new endpoint is closed until it names its permission")

    /** `@HasAuthority`, never a raw `@PreAuthorize` the catalogue check cannot see. */
    @ArchTest
    val noRawPreAuthorize: ArchRule = PlatformSecurityArchRules.noRawPreAuthorize

    /** Only the edge (a package named `edge`) knows how callers authenticate. */
    @ArchTest
    val jwtStaysAtTheEdge: ArchRule = PlatformSecurityArchRules.jwtStaysAtTheEdge

    companion object {
        private const val JOBS_PACKAGE = "hu.gergoimre.selfaccounting.app.platform.jobs.."
        private const val APP_PACKAGE = "hu.gergoimre.selfaccounting.app"
        private const val PLATFORM_PACKAGE = "$APP_PACKAGE.platform.."
        private const val GENERATED_JOOQ_PACKAGE = "$APP_PACKAGE.platform.generated.jooq.."

        private fun JavaClass.topLevelName(): String = name.substringAfterLast('.').substringBefore('$')

        private val HANDLER_MAPPINGS =
            listOf(
                GetMapping::class,
                PostMapping::class,
                PutMapping::class,
                PatchMapping::class,
                DeleteMapping::class,
                RequestMapping::class,
            )

        private val HANDLER: DescribedPredicate<JavaMethod> =
            DescribedPredicate.describe("handlers") { method -> HANDLER_MAPPINGS.any { method.isAnnotatedWith(it.java) } }

        /** Open without a token: the health status (§4.8) and, in the local profile only, the dev token. */
        private val PUBLIC_ENDPOINTS = setOf("HealthController.health", "DevTokenController.token")

        /** POSTs the browser makes on its own, which carry no Idempotency-Key; repeating one only logs it again. */
        private val SENT_BY_THE_BROWSER: DescribedPredicate<JavaMethod> =
            DescribedPredicate.describe("posted by the browser itself") {
                "${it.owner.simpleName}.${it.name}" ==
                    "CspReportController.report"
            }

        private val PUBLIC_ENDPOINT: DescribedPredicate<JavaMethod> =
            DescribedPredicate.describe("public endpoints") { "${it.owner.simpleName}.${it.name}" in PUBLIC_ENDPOINTS }

        private val IN_APP: DescribedPredicate<JavaClass> =
            DescribedPredicate.describe("in app") { it.packageName.startsWith(APP_PACKAGE) }

        /** A `*Repository` class (or its file's top-level functions, `*RepositoryKt`) and its nested classes. */
        private val REPOSITORY: DescribedPredicate<JavaClass> =
            DescribedPredicate.describe("a repository") {
                it.topLevelName().endsWith("Repository") || it.topLevelName().endsWith("RepositoryKt")
            }

        private val INTERNAL_REPOSITORY: DescribedPredicate<JavaClass> =
            DescribedPredicate.describe("a module's internal repository") {
                REPOSITORY.test(it) && ".internal" in it.packageName
            }

        /** Must equal the clock entries of config/detekt/detekt.yml's ForbiddenMethodCall (GateAlignmentTest). */
        val FORBIDDEN_CLOCK_CALLS =
            listOf(
                ClockCall(Instant::class.java, "now"),
                ClockCall(LocalDate::class.java, "now"),
                ClockCall(LocalDateTime::class.java, "now"),
                ClockCall(LocalTime::class.java, "now"),
                ClockCall(ZonedDateTime::class.java, "now"),
                ClockCall(OffsetDateTime::class.java, "now"),
                ClockCall(Year::class.java, "now"),
                ClockCall(YearMonth::class.java, "now"),
                ClockCall(System::class.java, "currentTimeMillis"),
                ClockCall(System::class.java, "nanoTime"),
                ClockCall(Clock::class.java, "systemUTC"),
                ClockCall(Clock::class.java, "systemDefaultZone"),
                ClockCall(Clock::class.java, "system", listOf(ZoneId::class.java)),
            )
    }
}
