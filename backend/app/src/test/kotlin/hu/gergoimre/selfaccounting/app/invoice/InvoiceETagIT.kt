package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.platform.web.etag.ETagMismatchException
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.concurrently
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedVatLine
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.writeWhileAnotherCommits
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/**
 * Every write to an invoice is based on the version the owner saw, sent back as If-Match
 * (docs/spring-platform-adoption.md §4.4, D6): a page that is out of date cannot overwrite a change
 * it never showed, whether the change came from another tab or from a background job.
 */
class InvoiceETagIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired lateinit var extraction: ExtractionService

    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var stored: Invoices

    @Autowired lateinit var tx: TransactionTemplate

    /** A correct reading of a domestic purchase addressed to the owner. */
    private val read =
        ExtractedInvoice(
            isInvoice = true,
            documentKind = "számla",
            supplierName = "Hosting Kft",
            supplierCountry = "HU",
            supplierTaxNumber = "11111111-2-42",
            customerName = "Saját EV",
            customerTaxNumbers = listOf(TestInvoices.OWN_TAX_NUMBER),
            invoiceNumber = "HK 2026/77",
            issueDate = "2026-11-05",
            deliveryDate = "2026-11-05",
            currency = "HUF",
            vatLines = listOf(ExtractedVatLine(ratePercent = "27", net = "10000", vat = "2700", gross = "12700")),
            totalNet = "10000",
            totalVat = "2700",
            totalGross = "12700",
            vatCharged = true,
            goodsOrServices = "SERVICES",
        )

    @BeforeEach
    fun enable() {
        `when`(extractor.enabled).thenReturn(true)
    }

    /** Mockito's matchers return null; a generic return type keeps Kotlin from null-checking it at the call site. */
    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    private fun extracted(reading: ExtractedInvoice = read): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading)
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()
                file(MockMultipartFile("files", "hk.pdf", "application/pdf", TestMails.PDF))
            }.andExpect { status { isOk() } }
        extraction.processPending()
        return InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
    }

    private fun url(id: InvoiceId) = "/api/v1/invoices/$id"

    /** A write to the invoice with [etag] as If-Match, none when null; [versionPath] finds the invoice's version in the answer. */
    private class Write(
        val versionPath: String,
        val send: (etag: String?) -> ResultActionsDsl,
    )

    private fun patch(
        id: InvoiceId,
        due: String = "2026-11-20",
    ) = Write("$.version") { etag ->
        mockMvc.patch(url(id)) {
            etag?.let { ifMatch(it) }
            contentType = MediaType.APPLICATION_JSON
            content = """{"paymentDueDate":"$due"}"""
        }
    }

    private fun confirm(id: InvoiceId) =
        Write("$.version") { etag ->
            mockMvc.post("${url(id)}/confirm") {
                idempotencyKey()
                etag?.let { ifMatch(it) }
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }
        }

    /** The invoice was misread; a new reading of its document is proposed, and accepting it is the write. */
    private fun accept(id: InvoiceId): Write {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(read)
        val proposal =
            mockMvc
                .post("${url(id)}/re-extract") { idempotencyKey() }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
                .let { json.mapper.readTree(it)["id"].asString() }
        return Write("$.invoice.version") { etag ->
            mockMvc.post("${url(id)}/proposals/$proposal/accept") {
                idempotencyKey()
                etag?.let { ifMatch(it) }
            }
        }
    }

    private fun misread() = extracted(read.copy(invoiceNumber = "HK 2026/7"))

    /** A write sent with the ETag of a version another write has replaced is refused and changes nothing. */
    private fun staleIsRefused(
        id: InvoiceId,
        write: Write,
    ) {
        val stale = mockMvc.currentETag(url(id))
        patch(id, due = "2026-11-30").send(mockMvc.currentETag(url(id))).andExpect { status { isOk() } }
        val before = invoices.get(id)

        write.send(stale).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }

        invoices.get(id) shouldBe before
    }

    private fun missingIsRefused(
        id: InvoiceId,
        write: Write,
    ) {
        val before = invoices.get(id)

        write.send(null).andExpect {
            status { isEqualTo(428) }
            jsonPath("$.code") { value("web.etag.if_match_required") }
        }

        invoices.get(id) shouldBe before
    }

    private fun freshIsTaken(
        id: InvoiceId,
        write: Write,
    ) {
        val before = invoices.get(id).version

        val answer =
            write.send(mockMvc.currentETag(url(id))).andExpect {
                status { isOk() }
                jsonPath(write.versionPath) { value(before + 1) }
            }

        answer.andReturn().response.getHeader("ETag") shouldBe "\"${before + 1}\""
        mockMvc.currentETag(url(id)) shouldBe "\"${before + 1}\""
    }

    /** Two writes sent at once from the same version: the HTTP statuses, in order. */
    private fun race(
        id: InvoiceId,
        write: Write,
    ): List<Pair<Int, String>> {
        val etag = mockMvc.currentETag(url(id))
        val send = { write.send(etag).andReturn().response }
        return concurrently(send, send).map { it.status to it.contentAsString }
    }

    private fun onlyOneWins(
        id: InvoiceId,
        write: Write,
    ): String {
        val (won, lost) = race(id, write)
        withClue(won.second) { won.first shouldBe 200 }
        withClue(lost.second) { lost.first shouldBe 409 }
        return json.mapper.readTree(lost.second)["code"].asString()
    }

    @Test
    fun `a correction based on an old version is refused and changes nothing`() {
        val id = extracted()
        staleIsRefused(id, patch(id))
    }

    @Test
    fun `a correction without If-Match is refused with 428 and changes nothing`() {
        val id = extracted()
        missingIsRefused(id, patch(id))
    }

    @Test
    fun `a correction based on the current version is taken and answers the next version as its ETag`() {
        val id = extracted()
        freshIsTaken(id, patch(id))
    }

    @Test
    fun `of two corrections sent at once from the same version, one is taken and the other refused`() {
        val id = extracted()
        onlyOneWins(id, patch(id)) shouldBe "web.etag.version_mismatch"
        count("audit_log", "action = 'INVOICE_PATCH'") shouldBe 1
    }

    @Test
    fun `a confirmation based on an old version is refused and changes nothing`() {
        val id = extracted()
        staleIsRefused(id, confirm(id))
    }

    @Test
    fun `a confirmation without If-Match is refused with 428 and changes nothing`() {
        val id = extracted()
        missingIsRefused(id, confirm(id))
    }

    @Test
    fun `a confirmation based on the current version is taken and answers the next version as its ETag`() {
        val id = extracted()
        freshIsTaken(id, confirm(id))
    }

    @Test
    fun `of two confirmations sent at once from the same version, one is taken and the other refused`() {
        val id = extracted()
        onlyOneWins(id, confirm(id)) shouldBe "web.etag.version_mismatch"
        count("audit_log", "action like 'INVOICE_CONFIRM%'") shouldBe 1
    }

    @Test
    fun `accepting a new reading based on an old version is refused and leaves the proposal open`() {
        val id = misread()
        val write = accept(id)
        staleIsRefused(id, write)
        count("invoice_proposal", "accepted_at is null") shouldBe 1
    }

    @Test
    fun `accepting a new reading without If-Match is refused with 428 and leaves the proposal open`() {
        val id = misread()
        missingIsRefused(id, accept(id))
        count("invoice_proposal", "accepted_at is null") shouldBe 1
    }

    @Test
    fun `accepting a new reading based on the current version is taken and answers the next version as its ETag`() {
        val id = misread()
        freshIsTaken(id, accept(id))
    }

    @Test
    fun `of two acceptances sent at once from the same version, one is taken and the other refused`() {
        val id = misread()
        // The loser is refused either for the version or, once the winner marked it, for the accepted proposal.
        onlyOneWins(id, accept(id))
        count("audit_log", "action = 'INVOICE_REEXTRACT_ACCEPT'") shouldBe 1
    }

    @Test
    fun `NAV's report merged into the invoice by the sync changes its ETag, so a page from before it cannot overwrite it`() {
        val id = extracted(read.copy(totalGross = "12070"))
        val before = mockMvc.currentETag(url(id))

        invoices.importFromSource(TestInvoices.purchase("HK 2026/77", "2026-11-05", 10_000, 2_700), "test")

        mockMvc.currentETag(url(id)) shouldNotBe before
        patch(id).send(before).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }
    }

    @Test
    fun `a write that lost the race to another one changes nothing`() {
        val id = extracted()
        val seen = stored.find(id)!!

        stored.saveAt(seen.copy(paymentDueDate = LocalDate.parse("2026-11-20")), withLines = false)
        shouldThrow<ETagMismatchException> {
            stored.saveAt(seen.copy(paymentDueDate = LocalDate.parse("2026-11-30")), withLines = false)
        }

        val now = stored.find(id)!!
        now.paymentDueDate shouldBe LocalDate.parse("2026-11-20")
        now.version shouldBe seen.version + 1
    }

    /**
     * The Telegram button names no version, so it must not write back a copy read before a background
     * job's change (here NAV's due date, stored by the sync) that committed while it was confirming.
     */
    @Test
    fun `a confirmation from Telegram while a background job writes the invoice keeps the job's change`() {
        val id = extracted()

        val confirmed =
            writeWhileAnotherCommits(tx, jdbc, "invoice", other = {
                val seen = stored.lock(id)!!
                stored.saveAt(seen.copy(paymentDueDate = LocalDate.parse("2026-11-20")), withLines = false)
            }) { invoices.confirm(id, null, "TELEGRAM", "telegram:1", ifMatch = null) }

        confirmed.invoice.paymentDueDate shouldBe LocalDate.parse("2026-11-20")
        stored.find(id)!!.paymentDueDate shouldBe LocalDate.parse("2026-11-20")
        count("audit_log", "action = 'INVOICE_CONFIRM'") shouldBe 1
    }

    @Test
    fun `new lines are a change of the invoice and give it a new version`() {
        val id = extracted()
        val seen = stored.find(id)!!

        stored.save(seen.copy(lines = listOf(seen.lines.single().copy(description = "Hosting, December"))), withLines = true)

        stored.find(id)!!.version shouldBe seen.version + 1
    }

    @Test
    fun `the invoice answers its version as the ETag`() {
        val id = extracted()

        mockMvc.get(url(id)).andExpect {
            header { string("ETag", "\"${invoices.get(id).version}\"") }
            jsonPath("$.version") { value(invoices.get(id).version) }
        }
    }
}
