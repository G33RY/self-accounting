package hu.gergoimre.selfaccounting.app.jobs

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.platform.web.altered
import hu.gergoimre.selfaccounting.app.platform.web.andExpectInvalidCursor
import hu.gergoimre.selfaccounting.app.platform.web.firstCursor
import hu.gergoimre.selfaccounting.app.platform.web.pageIds
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.util.UUID

/** The job journal in pages (D5, §4.5): by id, newest first (ids are UUIDv7). */
class JobRunListIT : IntegrationTest() {
    @BeforeEach
    fun runs() {
        jdbc.sql("delete from job_run").update()
        // Five runs started in the same instant: only the id orders them.
        repeat(5) { i ->
            jdbc
                .sql(
                    "insert into job_run (id, job, trigger, attempt, started_at, outcome, created_at, updated_at) " +
                        "values (:id, :job, 'MANUAL', 1, now(), 'SUCCEEDED', now(), now())",
                ).param("id", UUID.randomUUID())
                .param("job", "test-$i")
                .update()
        }
    }

    @Test
    fun `pages of two cover every run once, by id newest first, and the last has no next cursor`() {
        val pages = mockMvc.pageIds("/api/v1/job-runs", size = 2)

        pages.map { it.size } shouldBe listOf(2, 2, 1)
        pages.flatten() shouldContainExactly
            jdbc
                .sql("select id from job_run order by id desc")
                .query(UUID::class.java)
                .list()
                .map { it.toString() }
    }

    @Test
    fun `a cursor of a list with filters is refused`() {
        // The journal has no filters, so an alert cursor (which carries includeAcked) is one of other filters.
        jdbc
            .sql(
                "insert into alert (id, code, severity, message, dedupe_key, created_at, updated_at) " +
                    "select gen_random_uuid(), 'TEST', 'INFO', 'Test', 'test-' || n, now(), now() from generate_series(1, 3) n",
            ).update()
        val alertCursor = mockMvc.firstCursor("/api/v1/alerts", size = 2)

        mockMvc
            .get("/api/v1/job-runs") {
                param("size", "2")
                param("cursor", alertCursor)
            }.andExpectInvalidCursor()
    }

    @Test
    fun `an altered cursor is refused`() {
        val next = mockMvc.firstCursor("/api/v1/job-runs", size = 2)

        mockMvc
            .get("/api/v1/job-runs") {
                param("size", "2")
                param("cursor", altered(next))
            }.andExpectInvalidCursor()
    }
}
