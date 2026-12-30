package hu.gergoimre.selfaccounting.app.platform.config

import hu.gergoimre.platform.security.schema.PlatformSecuritySchemaInitializer
import hu.gergoimre.platform.web.schema.PlatformWebSchemaInitializer
import hu.gergoimre.platform.web.schema.SchemaManagement
import hu.gergoimre.selfaccounting.app.platform.security.ServiceClients
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy
import org.springframework.boot.flyway.autoconfigure.FlywayProperties
import org.springframework.boot.jdbc.DataSourceBuilder
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.datasource.SimpleDriverDataSource
import javax.sql.DataSource
import hu.gergoimre.platform.security.schema.SchemaManagement as SecuritySchemaManagement

/**
 * What the app does with the schema at start (docs/spring-platform-adoption.md §3.3), for its own
 * Flyway migrations and for the platform's (`platform-web`'s idempotency keys, `platform-security`'s roles). The serving app runs
 * as app_rw, which cannot change the schema, so it only validates: a migration not yet applied stops
 * the start. The deploy migrates first, in a separate run as app_owner ([AppProperties.migrateOnly]);
 * local development and the tests migrate at start ([AppProperties.migrateAtBoot]), as the owner
 * named by `spring.flyway.user`.
 */
@Configuration
class DatabaseMigration {
    /** Migrating also provisions the configured service client, with the same owner login ([ServiceClients]). */
    @Bean
    fun flywayMigrationStrategy(props: AppProperties) =
        FlywayMigrationStrategy { flyway ->
            if (migrates(props)) {
                flyway.migrate()
                ServiceClients.provision(DSL.using(flyway.configuration.dataSource, SQLDialect.POSTGRES), props.access.serviceClientId)
            } else {
                flyway.validate()
            }
        }

    /**
     * Replaces platform-web's own initializer, which migrates with the app's login: the same mode as
     * the app's Flyway, and when migrating, the same owner login Flyway uses.
     */
    @Bean
    fun platformWebSchemaInitializer(
        dataSource: DataSource,
        dataSourceProperties: DataSourceProperties,
        flyway: FlywayProperties,
        props: AppProperties,
    ): PlatformWebSchemaInitializer =
        if (migrates(props)) {
            PlatformWebSchemaInitializer(ownerDataSource(dataSource, dataSourceProperties, flyway), SchemaManagement.MIGRATE)
        } else {
            PlatformWebSchemaInitializer(dataSource, SchemaManagement.VALIDATE)
        }

    /** The same for platform-security's roles tables, which the app's Flyway runs after (its R__seed_roles.sql fills them). */
    @Bean
    fun platformSecuritySchemaInitializer(
        dataSource: DataSource,
        dataSourceProperties: DataSourceProperties,
        flyway: FlywayProperties,
        props: AppProperties,
    ): PlatformSecuritySchemaInitializer =
        if (migrates(props)) {
            PlatformSecuritySchemaInitializer(ownerDataSource(dataSource, dataSourceProperties, flyway), SecuritySchemaManagement.MIGRATE)
        } else {
            PlatformSecuritySchemaInitializer(dataSource, SecuritySchemaManagement.VALIDATE)
        }

    private fun migrates(props: AppProperties) = props.migrateOnly || props.migrateAtBoot

    /**
     * The login Flyway migrates with: `spring.flyway.user` when set, else the app's own. Unpooled:
     * it serves the one migration at start and holds no connection afterwards.
     */
    private fun ownerDataSource(
        dataSource: DataSource,
        dataSourceProperties: DataSourceProperties,
        flyway: FlywayProperties,
    ): DataSource {
        val user = flyway.user ?: return dataSource
        return DataSourceBuilder
            .create()
            .type(SimpleDriverDataSource::class.java)
            .url(flyway.url ?: dataSourceProperties.determineUrl())
            .username(user)
            .password(flyway.password)
            .build()
    }
}

/**
 * A bean only the serving app has: the deploy's migrate-only run ([AppProperties.migrateOnly])
 * starts no scheduler and no start-up job, it only migrates and upserts the configured rows.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@ConditionalOnBooleanProperty(name = ["app.migrate-only"], havingValue = false, matchIfMissing = true)
annotation class ServingOnly
