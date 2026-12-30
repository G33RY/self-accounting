package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.IntegrationTest.Companion.TEST_OWNER
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.concurrently
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.TelegramApproval
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.writeWhileAnotherCommits
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockMultipartFile
import org.springframework.mock.web.MockPart
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/**
 * If-Match on the filing mutations (D6, docs/spring-platform-adoption.md §4.4): the ETag is the row's
 * `rowVersion`, checked before the state machine, and raised by every change to the row.
 */
class FilingETagIT : IntegrationTest() {
    @Autowired lateinit var filings: FilingService

    @Autowired lateinit var repo: Filings

    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var tx: TransactionTemplate

    /** Each conditional write, with the state it starts from and the state it leaves the filing in. */
    enum class Write(
        val from: FilingState,
        val to: FilingState,
    ) {
        APPROVE(FilingState.AWAITING_APPROVAL, FilingState.APPROVED),
        MARK_SUBMITTED(FilingState.APPROVED, FilingState.SUBMITTED),
        MARK_SUBMITTED_WITH_RECEIPT(FilingState.APPROVED, FilingState.SUBMITTED),
        MARK_RESULT(FilingState.SUBMITTED, FilingState.ACCEPTED),
        MARK_PAID(FilingState.APPROVED, FilingState.APPROVED),
    }

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    /** November's nil VAT return, brought to [state] through the internal paths. */
    private fun november(state: FilingState): Filing {
        val filing = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()
        if (state != FilingState.AWAITING_APPROVAL) filings.approve(filing.id, "WEB", "test", null)
        if (state == FilingState.SUBMITTED) filings.markSubmitted(filing.id, "26-0001", "test")
        return current(filing.id).also { it.state shouldBe state }
    }

    private fun current(id: FilingId): Filing = checkNotNull(repo.get(id))

    private fun send(
        write: Write,
        id: FilingId,
        etag: String?,
    ): ResultActionsDsl {
        val url = "/api/v1/filings/$id"
        return when (write) {
            Write.APPROVE -> {
                mockMvc.post("$url/approve") {
                    idempotencyKey()
                    etag?.let { ifMatch(it) }
                }
            }

            Write.MARK_SUBMITTED -> {
                mockMvc.post("$url/mark-submitted") {
                    idempotencyKey()
                    etag?.let { ifMatch(it) }
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"submissionRef":"26-123"}"""
                }
            }

            Write.MARK_SUBMITTED_WITH_RECEIPT -> {
                mockMvc.multipart("$url/mark-submitted") {
                    idempotencyKey()
                    etag?.let { ifMatch(it) }
                    part(MockPart("submissionRef", "26-123".toByteArray()))
                    file(MockMultipartFile("receipt", "nyugta.pdf", "application/pdf", TestMails.PDF))
                }
            }

            Write.MARK_RESULT -> {
                mockMvc.post("$url/mark-result") {
                    idempotencyKey()
                    etag?.let { ifMatch(it) }
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"accepted":true}"""
                }
            }

            Write.MARK_PAID -> {
                mockMvc.post("$url/mark-paid") {
                    idempotencyKey()
                    etag?.let { ifMatch(it) }
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"amountHuf":{"amount":"0","currency":"HUF"}}"""
                }
            }
        }
    }

    private fun etag(version: Int) = ETagSupport.toETag(version)

    private fun ResultActionsDsl.response(): MockHttpServletResponse = andReturn().response

    @Test
    fun `a filing answers with its row version as the ETag, and a list row carries it too`() {
        val filing = november(FilingState.APPROVED)

        mockMvc.get("/api/v1/filings/${filing.id}").andExpect {
            status { isOk() }
            header { string(HttpHeaders.ETAG, etag(filing.rowVersion)) }
            jsonPath("$.rowVersion") { value(filing.rowVersion) }
            // The return's own version number is a different thing and stays as it was.
            jsonPath("$.version") { value(filing.version) }
        }
        // The list is newest period first: November's return leads it.
        mockMvc.get("/api/v1/filings?kind=VAT_RETURN").andExpect {
            jsonPath("$[0].id") { value(filing.id.toString()) }
            jsonPath("$[0].rowVersion") { value(filing.rowVersion) }
        }
    }

    @ParameterizedTest
    @EnumSource(Write::class)
    fun `a stale If-Match is refused and changes nothing`(write: Write) {
        val filing = november(write.from)
        val stale = etag(filing.rowVersion)
        // Another change to the row since the page read it (here a recomputation's touch, which keeps the state).
        repo.setState(filing.id, write.from)
        val before = current(filing.id)

        send(write, filing.id, stale).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }

        current(filing.id) shouldBe before
    }

    @ParameterizedTest
    @EnumSource(Write::class)
    fun `a write without If-Match is refused and changes nothing`(write: Write) {
        val filing = november(write.from)

        send(write, filing.id, etag = null).andExpect {
            status { isEqualTo(428) }
            jsonPath("$.code") { value("web.etag.if_match_required") }
        }

        current(filing.id) shouldBe filing
    }

    @ParameterizedTest
    @EnumSource(Write::class)
    fun `a write with the current ETag answers the next one`(write: Write) {
        val filing = november(write.from)

        send(write, filing.id, etag(filing.rowVersion)).andExpect {
            status { isOk() }
            header { string(HttpHeaders.ETAG, etag(filing.rowVersion + 1)) }
            jsonPath("$.rowVersion") { value(filing.rowVersion + 1) }
            jsonPath("$.state") { value(write.to.name) }
        }
    }

    @ParameterizedTest
    @EnumSource(Write::class)
    fun `two writes based on the same version, one is applied and the other is a conflict`(write: Write) {
        val filing = november(write.from)
        val read = etag(filing.rowVersion)

        val responses =
            concurrently(
                { send(write, filing.id, read).response() },
                { send(write, filing.id, read).response() },
            )

        responses.map { it.status } shouldContainExactly listOf(200, 409)
        responses.last().contentAsString.contains("web.etag.version_mismatch") shouldBe true
        current(filing.id).rowVersion shouldBe filing.rowVersion + 1
    }

    @Test
    fun `a stale ETag is a version conflict even where the state would refuse the write`() {
        val filing = november(FilingState.AWAITING_APPROVAL)
        val stale = etag(filing.rowVersion)
        filings.approve(filing.id, "WEB", "test", null)

        send(Write.APPROVE, filing.id, stale).andExpect { jsonPath("$.code") { value("web.etag.version_mismatch") } }
        // With the current ETag the state machine answers as before.
        send(Write.APPROVE, filing.id, etag(current(filing.id).rowVersion)).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("error.filing.notAwaitingApproval") }
        }
    }

    @Test
    fun `an approval from Telegram needs no If-Match and moves the ETag on`() {
        val filing = november(FilingState.AWAITING_APPROVAL)
        val before = mockMvc.get("/api/v1/filings/${filing.id}").response().getHeader(HttpHeaders.ETAG)

        filings.approveFromTelegram(filing.id, "telegram").shouldBeInstanceOf<TelegramApproval.Approved>()

        before shouldBe etag(filing.rowVersion)
        mockMvc.get("/api/v1/filings/${filing.id}").andExpect { header { string(HttpHeaders.ETAG, etag(filing.rowVersion + 1)) } }
        // The page that showed the filing before can no longer write over the approval.
        send(Write.MARK_PAID, filing.id, before).andExpect { jsonPath("$.code") { value("web.etag.version_mismatch") } }
    }

    /**
     * A recomputation reads the latest version before it replaces it. An approval that commits in
     * between stands: the recomputation does not overwrite it with SUPERSEDED, and its new figures come
     * as a new version that revises the approved one, as for any approved return whose figures change.
     */
    @Test
    fun `an approval that commits while a recomputation is under way stands, and the new figures revise it`() {
        val first = november(FilingState.AWAITING_APPROVAL)
        invoices.importFromSource(TestInvoices.sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")

        writeWhileAnotherCommits(tx, jdbc, "filing", other = { filings.approve(first.id, "WEB", TEST_OWNER, null) }) {
            filings.refreshAll()
        }

        current(first.id).state shouldBe FilingState.APPROVED
        count("audit_log", "action = 'FILING_SUPERSEDED' and subject_id = '${first.id}'") shouldBe 0
        val latest = repo.versions(FilingKind.VAT_RETURN, first.periodStart).first()
        latest.version shouldBe 2
        latest.revisesFilingId shouldBe first.id
    }

    @Test
    fun `a recomputation's new version is a new row at row version 0, and the version it supersedes moves on`() {
        val first = november(FilingState.AWAITING_APPROVAL)
        first.rowVersion shouldBe 0
        invoices.importFromSource(TestInvoices.sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        val invoice = jdbc.sql("select id from invoice where invoice_number = 'E-2026-11'").query(UUID::class.java).single()
        mockMvc
            .patch("/api/v1/invoices/$invoice") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$invoice"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"lines":[{"vatRate":0.27,"netAmount":120000,"vatAmount":32400,""" +
                    """"grossAmount":152400,"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        filings.refreshAll()

        val (second, superseded) = repo.versions(FilingKind.VAT_RETURN, first.periodStart)
        second.version shouldBe 2
        second.rowVersion shouldBe 0
        superseded.state shouldBe FilingState.SUPERSEDED
        superseded.rowVersion shouldBe first.rowVersion + 1
    }
}
