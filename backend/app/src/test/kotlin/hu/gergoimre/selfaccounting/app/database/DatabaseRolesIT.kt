package hu.gergoimre.selfaccounting.app.database

import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.dao.DataAccessException

/** The running app's login, app_rw, against the schema app_owner migrated (docs/spring-platform-adoption.md §3.3). */
class DatabaseRolesIT : IntegrationTest() {
    private fun refused(sql: String): String = shouldThrow<DataAccessException> { jdbc.sql(sql).update() }.mostSpecificCause.message!!

    @Test
    fun `the app's login reads and writes rows but cannot create, change or drop a table`() {
        jdbc.sql("select current_user").query(String::class.java).single() shouldBe "app_rw"
        jdbc.sql("delete from alert").update()

        refused("create table intruder (id int)") shouldContain "permission denied"
        refused("alter table invoice add column intruder int") shouldContain "must be owner"
        refused("drop table invoice") shouldContain "must be owner"
        refused("truncate table invoice") shouldContain "permission denied"
    }

    @Test
    fun `the app's login can read the migration history, the baseline and every migration, but not change it`() {
        jdbc.sql("select count(*) from flyway_schema_history").query(Int::class.java).single() shouldBe
            migrationVersions().size + repeatableMigrations().size + 1

        refused("delete from flyway_schema_history") shouldContain "permission denied"
        refused("update flyway_schema_history set success = false") shouldContain "permission denied"
    }

    @Test
    fun `every migration is applied as SQL by the schema owner, and the first module's table exists`() {
        val history =
            jdbc
                .sql("select version, type, success, installed_by from flyway_schema_history order by installed_rank")
                .query { rs, _ -> listOf(rs.getString(1), rs.getString(2), rs.getBoolean(3).toString(), rs.getString(4)) }
                .list()

        // The platform's tables are made first, so Flyway finds a schema that is not empty and baselines
        // it at version 1, below every migration (spring.flyway.baseline-version), then applies them all;
        // the repeatable ones (no version) last.
        history shouldContainExactly
            listOf(listOf("1", "BASELINE", "true", "app_owner")) +
            migrationVersions().map { listOf(it, "SQL", "true", "app_owner") } +
            repeatableMigrations().map { listOf(null, "SQL", "true", "app_owner") }
        jdbc.sql("select tableowner from pg_tables where tablename = 'audit_log'").query(String::class.java).single() shouldBe "app_owner"
    }

    /** The versions of the versioned migration files on the classpath, in order. */
    private fun migrationVersions(): List<String> =
        PathMatchingResourcePatternResolver()
            .getResources("classpath:db/migration/V*.sql")
            .map { it.filename!!.removePrefix("V").substringBefore("__") }
            .sorted()

    /** The repeatable migration files (`R__`), which Flyway records without a version. */
    private fun repeatableMigrations(): List<String> =
        PathMatchingResourcePatternResolver().getResources("classpath:db/migration/R__*.sql").map { it.filename!! }
}
