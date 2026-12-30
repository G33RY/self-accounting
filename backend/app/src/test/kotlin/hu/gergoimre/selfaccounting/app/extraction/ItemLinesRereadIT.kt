package hu.gergoimre.selfaccounting.app.extraction

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedVatLine
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

/**
 * Invoices the AI read before it read every item on its own, with several items folded into one line and
 * no NAV data to take the lines from: the item re-read reads their document once more for the items, only
 * when asked. Invented supplier and numbers.
 */
class ItemLinesRereadIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired lateinit var extraction: ExtractionService

    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var filings: Filings

    @Autowired lateinit var requests: JobRequests

    /** The reading from before: two items folded into one 27% line, no VAT summary read. */
    private val folded =
        ExtractedInvoice(
            isInvoice = true,
            documentKind = "számla",
            supplierName = "Example Supplies Kft",
            supplierCountry = "HU",
            supplierTaxNumber = "11111111-2-42",
            customerName = "Saját EV",
            customerTaxNumbers = listOf(TestInvoices.OWN_TAX_NUMBER),
            invoiceNumber = "ES-2026/601",
            issueDate = "2026-11-05",
            deliveryDate = "2026-11-05",
            currency = "HUF",
            vatLines = listOf(ExtractedVatLine(ratePercent = "27", net = "22000", vat = "5940", gross = "27940")),
            totalNet = "22000",
            totalVat = "5940",
            totalGross = "27940",
            vatCharged = true,
            goodsOrServices = "SERVICES",
        )

    /** The same document read item by item. */
    private val items =
        folded.copy(
            vatLines =
                listOf(
                    ExtractedVatLine(description = "Webtárhely", ratePercent = "27", net = "13500", vat = "3645", gross = "17145"),
                    ExtractedVatLine(description = "Domain", ratePercent = "27", net = "8500", vat = "2295", gross = "10795"),
                ),
            vatSummary = listOf(ExtractedVatLine(ratePercent = "27", net = "22000", vat = "5940", gross = "27940")),
        )

    @BeforeEach
    fun setUp() {
        `when`(extractor.enabled).thenReturn(true)
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json(start = "2026-01-01")
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    /** An invoice read the old way, confirmed; the next reading of its document is [next]. */
    private fun foldedInvoice(next: ExtractedInvoice = items): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(folded)
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()
                file(MockMultipartFile("files", "es.pdf", "application/pdf", TestMails.PDF))
            }.andExpect { status { isOk() } }
        extraction.processPending()
        val id = InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
        mockMvc
            .post("/api/v1/invoices/$id/confirm") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isOk() } }
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(next)
        clearInvocations(extractor)
        return id
    }

    private fun reread() {
        requests.request(JOB)
        settle()
    }

    private fun lines(id: InvoiceId) = InvoiceFields.string(invoices.get(id).lines)

    @Test
    fun `nothing is read again until the re-read is asked for`() {
        val id = foldedInvoice()

        clock.advance(Duration.ofHours(1))
        settle()

        verify(extractor, never()).extract(anyArg(), anyArg(), anyArg())
        lines(id) shouldBe "0.27|22000|5940|27940"
    }

    @Test
    fun `a folded line becomes the items read again, audited, and a second run reads nothing more`() {
        val id = foldedInvoice()

        reread()

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|8500|2295|10795"
        invoices.get(id).lines.map { it.description } shouldBe listOf("Webtárhely", "Domain")
        count("audit_log", "action = 'INVOICE_REEXTRACT_ACCEPT' and subject_id = '$id'") shouldBe 1

        reread()

        verify(extractor, times(1)).extract(anyArg(), anyArg(), anyArg())
    }

    @Test
    fun `lines the owner typed and lines NAV reported are not read again`() {
        val owned = foldedInvoice()
        jdbc
            .sql(
                "update invoice set field_sources = field_sources || '{\"lines\":\"OWNER\"}' where id = :id",
            ).param("id", owned.value)
            .update()

        reread()

        verify(extractor, never()).extract(anyArg(), anyArg(), anyArg())
        jdbc
            .sql(
                "update invoice set field_sources = field_sources || '{\"lines\":\"CLAUDE\"}', " +
                    "nav_values = '{\"lines\":\"x\"}' where id = :id",
            ).param("id", owned.value)
            .update()

        reread()

        verify(extractor, never()).extract(anyArg(), anyArg(), anyArg())
    }

    @Test
    fun `items read again that do not match the printed summary are not taken, and the owner is told`() {
        val id =
            foldedInvoice(
                items.copy(
                    vatLines =
                        listOf(
                            ExtractedVatLine(description = "Webtárhely", ratePercent = "27", net = "13500", vat = "3645", gross = "17145"),
                            ExtractedVatLine(description = "Domain", ratePercent = "27", net = "8000", vat = "2160", gross = "10160"),
                        ),
                ),
            )

        reread()

        lines(id) shouldBe "0.27|22000|5940|27940"
        jdbc
            .sql("select message from alert where code = 'ITEM_LINES_REREAD_DISAGREES'")
            .query(String::class.java)
            .single() shouldContain "ES-2026/601"
    }

    @Test
    fun `items that change a submitted return's figures ask for a self-revision and leave the submitted return as it was`() {
        // The AI misread the second item's net before: the items read again add 270 VAT.
        val id =
            foldedInvoice(
                items.copy(
                    vatLines =
                        listOf(
                            ExtractedVatLine(description = "Webtárhely", ratePercent = "27", net = "13500", vat = "3645", gross = "17145"),
                            ExtractedVatLine(description = "Domain", ratePercent = "27", net = "9500", vat = "2565", gross = "12065"),
                        ),
                    vatSummary = listOf(ExtractedVatLine(ratePercent = "27", net = "23000", vat = "6210", gross = "29210")),
                ),
            )
        requests.request(FILINGS_REFRESH_JOB)
        settle()
        val november = filings.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()
        jdbc
            .sql(
                "update filing set state = 'SUBMITTED', approved_at = now(), submitted_at = now(), " +
                    "submission_ref = '26-0002' where id = :id",
            ).param("id", november.id.value)
            .update()

        reread()

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|9500|2565|12065"
        count("alert", "code = 'SELF_REVISION_NEEDED'") shouldBe 1
        count("filing", "id = '${november.id.value}' and state = 'SUBMITTED'") shouldBe 1
    }

    private companion object {
        const val JOB = "item-lines-reread"
        const val FILINGS_REFRESH_JOB = "filings-refresh"
    }
}
