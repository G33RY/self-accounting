package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import tools.jackson.databind.JsonNode
import java.util.UUID

/**
 * The owner's request (2026-12-30): the documents page had no way to start entering an invoice by
 * hand; the only way in was a question the app asked. The owner gives the invoice's file and gets an
 * empty draft of it to fill in, without the app reading it. (invented data)
 */
class InvoiceByHandIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    private fun byHand(
        bytes: ByteArray,
        name: String = "example-receipt.pdf",
        type: String = "application/pdf",
    ) = mockMvc.multipart("/api/v1/invoices/by-hand") {
        idempotencyKey()
        file(MockMultipartFile("file", name, type, bytes))
    }

    private fun body(result: ResultActionsDsl): JsonNode = json.read(result.andReturn().response.contentAsString, JsonNode::class.java)

    private fun invoicesOf(documentId: String) = count("invoice", "document_id = '$documentId'")

    @Test
    fun `the owner gives the file and gets an empty draft to fill in, which the app does not read`() {
        val answer = body(byHand(TestMails.PDF).andExpect { status { isOk() } })
        val invoiceId = answer["invoiceId"].asString()
        val documentId = answer["documentId"].asString()

        mockMvc.get("/api/v1/invoices/$invoiceId").andExpect {
            status { isOk() }
            jsonPath("$.documentId") { value(documentId) }
            jsonPath("$.verification") { value("MANUAL") }
            jsonPath("$.status") { value("NEEDS_REVIEW") }
            jsonPath("$.invoiceNumber") { value(null) }
        }
        settle()
        // Not queued for reading: no second draft appears from the same file.
        mockMvc.get("/api/v1/documents/$documentId").andExpect { jsonPath("$.status") { value("NEEDS_REVIEW") } }
        invoicesOf(documentId) shouldBe 1
    }

    @Test
    fun `the same file again opens the draft already made from it`() {
        val first = body(byHand(TestMails.PDF + "first".toByteArray()).andExpect { status { isOk() } })
        val again = body(byHand(TestMails.PDF + "first".toByteArray()).andExpect { status { isOk() } })

        again["invoiceId"].asString() shouldBe first["invoiceId"].asString()
        invoicesOf(first["documentId"].asString()) shouldBe 1
    }

    @Test
    fun `a reading that finishes after the owner chose to enter it by hand makes no second invoice`() {
        val answer = body(byHand(TestMails.PDF + "late".toByteArray()).andExpect { status { isOk() } })
        val documentId = answer["documentId"].asString()

        val read =
            invoices.createFromDocument(
                InvoiceData(
                    direction = InvoiceDirection.INBOUND,
                    source = InvoiceSourceKind.UPLOAD,
                    documentId = DocumentId(UUID.fromString(documentId)),
                    invoiceNumber = "EX-2026-0501",
                ),
                "test",
            )

        read.value.toString() shouldBe answer["invoiceId"].asString()
        invoicesOf(documentId) shouldBe 1
    }

    @Test
    fun `a file the app does not keep is refused with the reason`() {
        byHand("hello".toByteArray(), "notes.txt", "text/plain").andExpect {
            status { is4xxClientError() }
            jsonPath("$.code") { value("error.document.unsupportedType") }
        }
    }
}
