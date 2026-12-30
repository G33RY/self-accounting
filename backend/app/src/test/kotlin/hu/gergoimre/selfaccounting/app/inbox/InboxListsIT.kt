package hu.gergoimre.selfaccounting.app.inbox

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

/** The alert list and the audit log in pages (D5, §4.5). */
class InboxListsIT : IntegrationTest() {
    @BeforeEach
    fun rows() {
        jdbc.sql("delete from audit_log").update()
        // Three alerts raised in the same instant: the id breaks the tie. Two are acknowledged.
        listOf(
            "2026-12-01T10:00:00Z" to false,
            "2026-12-05T10:00:00Z" to true,
            "2026-12-05T10:00:00Z" to false,
            "2026-12-05T10:00:00Z" to false,
            "2026-12-07T10:00:00Z" to true,
            "2026-12-09T10:00:00Z" to false,
        ).forEachIndexed { i, (createdAt, acked) ->
            jdbc
                .sql(
                    "insert into alert (id, code, severity, message, dedupe_key, acked_at, created_at, updated_at) " +
                        "values (:id, 'TEST', 'INFO', 'Test', :key, :acked::timestamptz, :at::timestamptz, :at::timestamptz)",
                ).param("id", UUID.randomUUID())
                .param("key", "test-$i")
                .param("acked", if (acked) createdAt else null)
                .param("at", createdAt)
                .update()
        }
        repeat(5) { i ->
            jdbc
                .sql(
                    "insert into audit_log (id, actor, action, created_at, updated_at) " +
                        "values (:id, 'test', 'TEST_$i', now(), now())",
                ).param("id", UUID.randomUUID())
                .update()
        }
    }

    private fun ids(sql: String) =
        jdbc
            .sql(sql)
            .query(UUID::class.java)
            .list()
            .map { it.toString() }

    @Test
    fun `pages of two cover every open alert once, newest first with ties by id, and the last has no next cursor`() {
        val pages = mockMvc.pageIds("/api/v1/alerts", size = 2)

        pages.map { it.size } shouldBe listOf(2, 2)
        pages.flatten() shouldContainExactly ids("select id from alert where acked_at is null order by created_at desc, id desc")
    }

    @Test
    fun `with includeAcked the pages cover the acknowledged alerts too`() {
        val pages = mockMvc.pageIds("/api/v1/alerts", size = 2, params = mapOf("includeAcked" to "true"))

        pages.map { it.size } shouldBe listOf(2, 2, 2)
        pages.flatten() shouldContainExactly ids("select id from alert order by created_at desc, id desc")
    }

    @Test
    fun `an alert cursor sent with another includeAcked is refused`() {
        val next = mockMvc.firstCursor("/api/v1/alerts", size = 2)

        mockMvc
            .get("/api/v1/alerts") {
                param("size", "2")
                param("includeAcked", "true")
                param("cursor", next)
            }.andExpectInvalidCursor()
    }

    @Test
    fun `an altered alert cursor is refused`() {
        val next = mockMvc.firstCursor("/api/v1/alerts", size = 2)

        mockMvc
            .get("/api/v1/alerts") {
                param("size", "2")
                param("cursor", altered(next))
            }.andExpectInvalidCursor()
    }

    @Test
    fun `pages of two cover every audit entry once, by id newest first, and the last has no next cursor`() {
        val pages = mockMvc.pageIds("/api/v1/audit-log", size = 2)

        pages.map { it.size } shouldBe listOf(2, 2, 1)
        pages.flatten() shouldContainExactly ids("select id from audit_log order by id desc")
    }

    @Test
    fun `an audit cursor sent with a filter is refused`() {
        // The audit log has no filters, so an alert cursor (which carries includeAcked) is one of other filters.
        val alertCursor = mockMvc.firstCursor("/api/v1/alerts", size = 2)

        mockMvc
            .get("/api/v1/audit-log") {
                param("size", "2")
                param("cursor", alertCursor)
            }.andExpectInvalidCursor()
    }

    @Test
    fun `an altered audit cursor is refused`() {
        val next = mockMvc.firstCursor("/api/v1/audit-log", size = 2)

        mockMvc
            .get("/api/v1/audit-log") {
                param("size", "2")
                param("cursor", altered(next))
            }.andExpectInvalidCursor()
    }
}
