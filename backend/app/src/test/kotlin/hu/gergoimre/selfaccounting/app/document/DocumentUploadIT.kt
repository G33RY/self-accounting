package hu.gergoimre.selfaccounting.app.document

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.intake.TestMails
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart

class DocumentUploadIT : IntegrationTest() {
    @Autowired
    lateinit var extraction: ExtractionService

    @Test
    fun `an uploaded PDF can be listed and downloaded byte for byte`() {
        val documentId =
            mockMvc
                .multipart("/api/v1/documents") {
                    idempotencyKey()

                    file(MockMultipartFile("files", "szamla.pdf", "application/pdf", TestMails.PDF))
                }.andExpect {
                    status { isOk() }
                    jsonPath("$[0].documentId") { isString() }
                    jsonPath("$[0].duplicate") { value(false) }
                }.andReturn()
                .response.contentAsString
                .let { JsonPath.read<String>(it, "$[0].documentId") }

        mockMvc.get("/api/v1/documents").andExpect { jsonPath("$.items[0].fileName") { value("szamla.pdf") } }
        mockMvc.get("/api/v1/documents/$documentId/file").andExpect {
            status { isOk() }
            content { contentType("application/pdf") }
            content { bytes(TestMails.PDF) }
        }
    }

    @Test
    fun `a file that is not a PDF, XML or image is reported back and not stored`() {
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()

                file(MockMultipartFile("files", "notes.txt", "text/plain", "hello".toByteArray()))
            }.andExpect { jsonPath("$[0].error") { exists() } }

        count("document") shouldBe 0
    }

    @Test
    fun `without an Anthropic key an uploaded invoice waits for manual entry with a question`() {
        mockMvc.multipart("/api/v1/documents") {
            idempotencyKey()

            file(MockMultipartFile("files", "szamla.pdf", "application/pdf", TestMails.PDF))
        }

        extraction.processPending()

        count("document", "status = 'NEEDS_REVIEW'") shouldBe 1
        count("invoice", "status = 'NEEDS_REVIEW' and document_id = (select id from document)") shouldBe 1
        count("question", "kind = 'MANUAL_ENTRY' and status = 'OPEN' and subject_type = 'invoice'") shouldBe 1
    }
}
