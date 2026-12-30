package hu.gergoimre.selfaccounting.app.document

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

/** The document list in pages (D5, §4.5): newest received first, ties by id. */
class DocumentListIT : IntegrationTest() {
    @BeforeEach
    fun documents() {
        // Three documents received in the same instant: the id breaks the tie.
        listOf(
            "2026-12-01T10:00:00Z" to "LINKED",
            "2026-12-05T10:00:00Z" to "NEEDS_REVIEW",
            "2026-12-05T10:00:00Z" to "LINKED",
            "2026-12-05T10:00:00Z" to "NEEDS_REVIEW",
            "2026-12-07T10:00:00Z" to "LINKED",
            "2026-12-09T10:00:00Z" to "NEEDS_REVIEW",
        ).forEachIndexed { i, (receivedAt, status) ->
            jdbc
                .sql(
                    "insert into document (id, sha256, source, mime_type, size_bytes, storage_key, status, " +
                        "received_at, created_at, updated_at) values (:id, :sha, 'UPLOAD', 'application/pdf', 1, :key, :status, " +
                        ":at::timestamptz, :at::timestamptz, :at::timestamptz)",
                ).param("id", UUID.randomUUID())
                .param("sha", i.toString().padStart(64, '0'))
                .param("key", "doc-$i")
                .param("status", status)
                .param("at", receivedAt)
                .update()
        }
    }

    private fun expected(where: String = "true") =
        jdbc
            .sql("select id from document where $where order by received_at desc, id desc")
            .query(UUID::class.java)
            .list()
            .map { it.toString() }

    @Test
    fun `pages of two cover every document once, newest received first with ties by id, and the last has no next cursor`() {
        val pages = mockMvc.pageIds("/api/v1/documents", size = 2)

        pages.map { it.size } shouldBe listOf(2, 2, 2)
        pages.flatten() shouldContainExactly expected()
    }

    @Test
    fun `the status filter still applies to the pages`() {
        val pages = mockMvc.pageIds("/api/v1/documents", size = 2, params = mapOf("status" to "NEEDS_REVIEW"))

        pages.map { it.size } shouldBe listOf(2, 1)
        pages.flatten() shouldContainExactly expected("status = 'NEEDS_REVIEW'")
    }

    @Test
    fun `a cursor sent with another status is refused`() {
        val next = mockMvc.firstCursor("/api/v1/documents", size = 2)

        mockMvc
            .get("/api/v1/documents") {
                param("size", "2")
                param("status", "LINKED")
                param("cursor", next)
            }.andExpectInvalidCursor()
    }

    @Test
    fun `an altered cursor is refused`() {
        val next = mockMvc.firstCursor("/api/v1/documents", size = 2)

        mockMvc
            .get("/api/v1/documents") {
                param("size", "2")
                param("cursor", altered(next))
            }.andExpectInvalidCursor()
    }
}
