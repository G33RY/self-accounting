package hu.gergoimre.selfaccounting.app.document

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.document.internal.IntegrityResult
import hu.gergoimre.selfaccounting.app.document.internal.StorageIntegrity
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * A document whose stored original is gone (e.g. lost local storage) is a clear 404 and one critical alert, found by the daily check
 * too.
 */
class StoredFileMissingIT : IntegrationTest() {
    @Autowired lateinit var props: AppProperties

    @Autowired lateinit var integrity: StorageIntegrity

    private fun upload(name: String): UUID {
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()

                file(MockMultipartFile("files", name, "application/pdf", TestMails.PDF + name.toByteArray()))
            }.andExpect { status { isOk() } }
        return jdbc
            .sql("select id from document where file_name = :name")
            .param("name", name)
            .query(UUID::class.java)
            .single()
    }

    private fun lose(id: UUID): String {
        val key =
            jdbc
                .sql("select storage_key from document where id = :id")
                .param("id", id)
                .query(String::class.java)
                .single()
        Files.delete(Path.of(props.storage.localDir).resolve(key))
        return key
    }

    private fun alerts(id: UUID) = count("alert", "code = 'DOCUMENT_FILE_MISSING' and severity = 'CRITICAL' and subject_id = '$id'")

    @Test
    fun `downloading a document whose stored file is gone is a 404 naming it, with one critical alert`() {
        val id = upload("lost.pdf")
        val key = lose(id)

        repeat(2) {
            mockMvc.get("/api/v1/documents/$id/file").andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("error.document.fileMissing") }
                jsonPath("$.params.key") { value(key) }
            }
        }

        alerts(id) shouldBe 1
        jdbc.sql("select message from alert where code = 'DOCUMENT_FILE_MISSING'").query(String::class.java).single() shouldBe
            "The document lost.pdf has no stored file under $key. " +
            "Originals must be kept for 8 years: restore it from the backup or get the original again."
    }

    @Test
    fun `the daily check finds a missing file before anyone opens it, in bounded batches that wrap around`() {
        val kept = upload("kept.pdf")
        val lost = upload("lost.pdf")
        lose(lost)

        integrity.check(limit = 1) shouldBe IntegrityResult(checked = 1, missing = 0)
        integrity.check(limit = 1) shouldBe IntegrityResult(checked = 1, missing = 1)
        // Past the last document it starts over from the first.
        integrity.check(limit = 1) shouldBe IntegrityResult(checked = 1, missing = 0)
        integrity.check(limit = 5) shouldBe IntegrityResult(checked = 1, missing = 1)

        alerts(lost) shouldBe 1
        alerts(kept) shouldBe 0
    }
}
