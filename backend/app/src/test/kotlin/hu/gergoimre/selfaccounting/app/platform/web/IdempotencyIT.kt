package hu.gergoimre.selfaccounting.app.platform.web

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockPart
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.util.UUID

/**
 * A POST repeated with its Idempotency-Key has its effect once and gets the first answer again
 * (docs/spring-platform-adoption.md §4.3, step 9): the client retries with the same key after a
 * timeout or a lost answer.
 */
@Import(TestEndpoints::class)
class IdempotencyIT : IntegrationTest() {
    @Autowired lateinit var filings: Filings

    @Autowired lateinit var endpoints: TestEndpoints

    private fun upload(
        key: String?,
        fileName: String = "szamla.pdf",
        bytes: ByteArray = TestMails.PDF,
    ) = mockMvc.multipart("/api/v1/documents") {
        key?.let { header("Idempotency-Key", it) }
        part(filePart("files", fileName, "application/pdf", bytes))
    }

    /**
     * A file as a request part: the server's multipart parsing gives parts, which the idempotency
     * filter hashes, where MockMvc's `file()` adds no part.
     */
    private fun filePart(
        name: String,
        fileName: String,
        type: String,
        bytes: ByteArray,
    ) = MockPart(name, fileName, bytes).apply { headers.contentType = MediaType.parseMediaType(type) }

    private fun ResultActionsDsl.body(status: Int): String =
        andExpect { status { isEqualTo(status) } }.andReturn().response.getContentAsString(Charsets.UTF_8)

    private fun bankImport(key: String) =
        mockMvc.multipart("/api/v1/bank-imports") {
            header("Idempotency-Key", key)
            part(filePart("file", "nov.csv", "text/csv", STATEMENT.toByteArray()))
            param("accountId", firstBankAccount())
        }

    private fun intake(key: String) =
        mockMvc.post("/api/v1/intake/email") {
            header(HttpHeaders.AUTHORIZATION, serviceToken())
            header("Idempotency-Key", key)
            header("X-Intake-Key", key)
            contentType = MediaType.parseMediaType("message/rfc822")
            content = MAIL
        }

    /** The November VAT return, a nil return awaiting approval once the profile is saved. */
    private fun novemberReturn(): UUID {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
        return filings
            .versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01"))
            .first()
            .id.value
    }

    /** A retry sends the same request: the same key and the same [etag] as `If-Match`. */
    private fun approve(
        id: UUID,
        key: String,
        etag: String = mockMvc.currentETag("/api/v1/filings/$id"),
    ) = mockMvc.post("/api/v1/filings/$id/approve") {
        header("Idempotency-Key", key)
        ifMatch(etag)
    }

    private fun markSubmitted(
        id: UUID,
        key: String,
        etag: String,
    ) = mockMvc.multipart("/api/v1/filings/$id/mark-submitted") {
        header("Idempotency-Key", key)
        ifMatch(etag)
        part(MockPart("submissionRef", "26-123".toByteArray()))
        part(filePart("receipt", "nyugta.pdf", "application/pdf", TestMails.PDF))
    }

    @Test
    fun `a POST without a key is refused before it has any effect`() {
        upload(key = null).andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("request.idempotency_key_required") }
        }
        count("document") shouldBe 0
    }

    @Test
    fun `an upload repeated with its key stores one document and answers the same`() {
        val key = UUID.randomUUID().toString()

        val first = upload(key).body(200)
        val again = upload(key).body(200)

        again shouldBe first
        count("document") shouldBe 1
    }

    @Test
    fun `a key reused for another request is refused with 422`() {
        val key = UUID.randomUUID().toString()
        upload(key).body(200)

        upload(key, "masik.pdf", "%PDF-1.4\n%another\n".toByteArray()).andExpect {
            status { isUnprocessableContent() }
            jsonPath("$.code") { value("request.idempotency_payload_mismatch") }
        }
        count("document") shouldBe 1
    }

    @Test
    fun `an approval repeated with its key approves once and answers the same, where a new key is refused`() {
        val id = novemberReturn()
        val key = UUID.randomUUID().toString()

        val etag = mockMvc.currentETag("/api/v1/filings/$id")
        val first = approve(id, key, etag).body(200)
        approve(id, key, etag).body(200) shouldBe first

        count("audit_log", "action = 'FILING_APPROVED'") shouldBe 1
        approve(id, UUID.randomUUID().toString()).body(409)
    }

    @Test
    fun `a submission with its receipt, repeated with its key, stores the receipt once`() {
        val id = novemberReturn()
        approve(id, UUID.randomUUID().toString()).body(200)
        val key = UUID.randomUUID().toString()

        val etag = mockMvc.currentETag("/api/v1/filings/$id")
        val first = markSubmitted(id, key, etag).body(200)
        markSubmitted(id, key, etag).body(200) shouldBe first

        count("document") shouldBe 1
    }

    @Test
    fun `a bank import repeated with its key imports once and answers the same`() {
        val key = UUID.randomUUID().toString()

        val first = bankImport(key).body(200)
        bankImport(key).body(200) shouldBe first

        count("bank_import") shouldBe 1
    }

    @Test
    fun `an intake mail repeated with its key is stored once and answered 202 both times`() {
        val key = UUID.randomUUID().toString()

        val first = intake(key).body(202)
        intake(key).body(202) shouldBe first

        count("intake_mail") shouldBe 1
    }

    @Test
    fun `after a server error the same key runs the request again`() {
        endpoints.flakyCalls.set(0)
        val key = UUID.randomUUID().toString()
        val flaky = { mockMvc.post("/api/v1/test/flaky") { header("Idempotency-Key", key) } }

        flaky().body(500)
        flaky().andExpect {
            status { isOk() }
            jsonPath("$.call") { value(2) }
        }
        endpoints.flakyCalls.get() shouldBe 2
    }

    companion object {
        /** One mail, built once: a rebuilt one has a new MIME boundary, so it is another payload. */
        private val MAIL =
            TestMails.mail("Szállító Kft <szamla@szallito.hu>", "Számla", listOf(Triple("szamla.pdf", "application/pdf", TestMails.PDF)))

        private val STATEMENT =
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            TOPUP,Current,2026-11-02 10:00:00,2026-11-02 10:00:05,Payment from Ugyfel Kft,127000.00,0.00,HUF,COMPLETED,127000.00
            """.trimIndent()
    }
}
