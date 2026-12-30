// Spring Boot application: persistence, REST API, schedulers, Telegram, intake, storage.
import org.jooq.meta.jaxb.Logging

plugins {
    id("app.spring-conventions")
    id("app.quality-conventions")
    alias(libs.plugins.jooq.codegen)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":nav"))
    implementation(platform(libs.platform.bom))
    implementation(libs.platform.core)
    implementation(libs.platform.observability)
    implementation(libs.platform.web)
    implementation(libs.platform.security)
    implementation(platform(libs.modulith.bom))
    implementation(libs.modulith.starter.core)
    implementation(libs.modulith.starter.jdbc)
    // The registry SPI: EventPublications marks stale publications failed itself (no Modulith scheduler).
    implementation(libs.modulith.events.core)

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.jooq)
    implementation(libs.jooq.kotlin)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.restclient)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.security.oauth2.resource.server)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.micrometer.tracing.opentelemetry)
    implementation(libs.micrometer.tracing.bridge.otel)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.kotlin.reflect)
    implementation(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)
    implementation(libs.angus.mail)
    implementation(libs.springdoc)
    implementation(libs.anthropic)
    implementation(libs.awssdk.s3)

    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.security.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit)
    testImplementation(libs.archunit)
    testImplementation(libs.modulith.starter.test)
    testImplementation(libs.awaitility)
    testImplementation(testFixtures(project(":core")))
    testImplementation(testFixtures(project(":nav")))
    testImplementation(testFixtures(libs.platform.observability))
    testImplementation(testFixtures(libs.platform.security))

    jooqCodegen(libs.postgresql.codegen)
}

// ---- jOOQ codegen (kotlin-backend-foundation §02) -------------------------------------------------
// The build migrates a throwaway Postgres and generates the jOOQ classes from it into
// build/generated-src/jooq, never committed. Locally that is the `codegen` service of compose.yaml
// (`docker compose up -d codegen`, port CODEGEN_PG_PORT, default 5433); the Docker build starts its own
// (deploy/Dockerfile). The database has production's roles, which the grants migration names.
// The platform's schemas come from the library jars, each under its own history table as at runtime,
// then the app's migrations; Flyway's command-line entry point runs them on an explicit classpath
// (its Gradle plugin cannot load the Postgres support here).
val codegenPort = providers.environmentVariable("CODEGEN_PG_PORT").orElse("5433").get()
val codegenUrl = "jdbc:postgresql://localhost:$codegenPort/codegen"
val migrations = layout.projectDirectory.dir("src/main/resources/db/migration")
val codegenMigrate: Configuration by configurations.creating {
    // Otherwise slf4j-nop wins over logback and Flyway's errors are silent.
    exclude(group = "org.slf4j", module = "slf4j-nop")
}
dependencies {
    // Its POM pulls every database's Flyway support, some not on Maven Central: keep only what Postgres needs.
    codegenMigrate(libs.flyway.commandline) { exclude(group = "org.flywaydb") }
    codegenMigrate(libs.flyway.core.codegen)
    codegenMigrate(libs.flyway.command.mcp.codegen)
    codegenMigrate(libs.flyway.postgresql.codegen)
    codegenMigrate(libs.postgresql.codegen)
    codegenMigrate(platform(libs.platform.bom))
    codegenMigrate(libs.platform.web)
    codegenMigrate(libs.platform.security)
}
/** (history table, location), the pairs the library schema initializers and the app's Flyway use at runtime. */
val schemaOwners =
    listOf(
        "platform_web_schema_history" to "classpath:platform/web/schema",
        "platform_security_schema_history" to "classpath:platform/security/schema",
        "flyway_schema_history" to "filesystem:${migrations.asFile.absolutePath}",
    )

val generatedJooq = layout.buildDirectory.dir("generated-src/jooq")

/**
 * One Flyway command against the codegen database. It runs only when the migrations, the library
 * schemas or the generated sources changed, so a build with nothing to regenerate needs no database.
 */
fun JavaExec.flyway(vararg arguments: String) {
    group = "jooq"
    classpath = codegenMigrate
    mainClass = "org.flywaydb.commandline.Main"
    args("-url=$codegenUrl", "-user=codegen", "-password=codegen", *arguments)
    inputs.dir(migrations)
    inputs.files(codegenMigrate)
    val done = layout.buildDirectory.file("codegen/$name.done")
    outputs.file(done)
    // A local copy: a lambda that reached the script's own property could not be configuration-cached.
    val jooqSources = generatedJooq
    outputs.upToDateWhen { jooqSources.get().asFile.isDirectory }
    doLast { done.get().asFile.writeText("") }
}

// Flyway's clean instead of a psql DROP SCHEMA, so the build needs no Postgres client on the host.
val resetCodegenDb by tasks.registering(JavaExec::class) {
    flyway("-cleanDisabled=false", "clean")
}
val codegenMigrations =
    schemaOwners.mapIndexed { index, (table, location) ->
        tasks.register<JavaExec>("codegenMigrate$index") {
            dependsOn(if (index == 0) resetCodegenDb else "codegenMigrate${index - 1}")
            // -baselineVersion=0 keeps the fresh database from baselining past a real migration.
            flyway("-table=$table", "-locations=$location", "-baselineOnMigrate=true", "-baselineVersion=0", "migrate")
        }
    }

jooq {
    configuration {
        logging = Logging.WARN
        jdbc {
            driver = "org.postgresql.Driver"
            url = codegenUrl
            user = "codegen"
            password = "codegen"
        }
        generator {
            name = "org.jooq.codegen.KotlinGenerator"
            database {
                name = "org.jooq.meta.postgres.PostgresDatabase"
                inputSchema = "public"
                excludes = schemaOwners.joinToString("|") { it.first }
            }
            generate {
                isKotlinNotNullRecordAttributes = true
                isKotlinNotNullPojoAttributes = true
                isDeprecated = false
                // Paths from a parent to its children: the self-reference filing.revises_filing_id has no
                // unambiguous name for one, and queries join children explicitly.
                isImplicitJoinPathsToMany = false
            }
            target {
                packageName = "hu.gergoimre.selfaccounting.app.platform.generated.jooq"
                directory = generatedJooq.get().asFile.path
            }
        }
    }
}
tasks.named("jooqCodegen") {
    dependsOn(codegenMigrations.last())
    inputs.dir(migrations)
}
sourceSets.main {
    kotlin.srcDir(generatedJooq)
}
tasks.compileKotlin {
    dependsOn("jooqCodegen")
}

tasks.test {
    // Spring keeps every distinct test context (the full app, and one per module test) for the run.
    maxHeapSize = "2g"
    // Each fork is its own JVM with its own Testcontainers Postgres and storage directory
    // (IntegrationTest's companion), so test classes in different forks never share a database.
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    // GateAlignmentTest compares the detekt clock list with ArchitectureTest's, and core's detekt list with the shared one.
    val detektConfig = rootProject.layout.projectDirectory.file("config/detekt/detekt.yml")
    inputs.file(detektConfig)
    systemProperty("detekt.config", detektConfig.asFile.absolutePath)
    val coreDetektConfig = rootProject.layout.projectDirectory.file("config/detekt/core.yml")
    inputs.file(coreDetektConfig)
    systemProperty("detekt.coreConfig", coreDetektConfig.asFile.absolutePath)
    // IntegrationTest creates production's database roles with the deploy's own init script.
    val rolesScript = rootProject.layout.projectDirectory.file("../deploy/db-init/10-roles.sh")
    inputs.file(rolesScript)
    systemProperty("db.rolesScript", rolesScript.asFile.absolutePath)
    // PostgresImageTest keeps the tests' and the local databases' Postgres equal to production's.
    val productionCompose = rootProject.layout.projectDirectory.file("../deploy/docker-compose.yml")
    inputs.file(productionCompose)
    systemProperty("compose.production", productionCompose.asFile.absolutePath)
    val localCompose = rootProject.layout.projectDirectory.file("compose.yaml")
    inputs.file(localCompose)
    systemProperty("compose.local", localCompose.asFile.absolutePath)
    // Integration tests need Docker (Testcontainers). Colima does not provide /var/run/docker.sock,
    // so point Testcontainers at its socket unless the environment already names a Docker host.
    val colimaSocket = file("${System.getProperty("user.home")}/.colima/default/docker.sock")
    if (System.getenv("DOCKER_HOST").isNullOrBlank() && colimaSocket.exists()) {
        environment("DOCKER_HOST", "unix://${colimaSocket.absolutePath}")
        environment("TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE", "/var/run/docker.sock")
    }
}
