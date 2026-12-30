package hu.gergoimre.selfaccounting.app.invoice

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
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.nav.NavXml
import hu.gergoimre.selfaccounting.app.nav.NavXml.Line
import hu.gergoimre.selfaccounting.app.nav.NavXml.Summary
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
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
 * "nav respondedn with two line items which fixed the first line but didnt add a second": invoices read
 * from a PDF and reported by NAV before NAV's lines replaced the reading's keep the AI's lines. The repair
 * job gives them NAV's lines from the stored NAV XML. Invented supplier and numbers.
 */
class NavLinesRepairIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired lateinit var extraction: ExtractionService

    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var filings: Filings

    @Autowired lateinit var requests: JobRequests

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

    /**
     * A purchase read from its PDF as one 27% line of 22,000 and confirmed, then reported by NAV with two
     * items, stored as before the fix: the AI's line kept, NAV's two lines only in NAV's values.
     */
    private fun damagedInvoice(
        number: String,
        day: String,
        navLines: List<Line> = listOf(Line("13500", vat = "3645"), Line("8500", vat = "2295")),
    ): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading(number, day))
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()
                file(MockMultipartFile("files", "$number.pdf", "application/pdf", TestMails.PDF + number.toByteArray()))
            }.andExpect { status { isOk() } }
        extraction.processPending()
        val id =
            InvoiceId(
                jdbc
                    .sql("select id from invoice where invoice_number = :n")
                    .param("n", number)
                    .query(UUID::class.java)
                    .single(),
            )
        mockMvc
            .post("/api/v1/invoices/$id/confirm") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isOk() } }
        val aiLines =
            jdbc
                .sql("select * from invoice_vat_line where invoice_id = :id")
                .param("id", id.value)
                .query()
                .listOfRows()
        val summary =
            Summary(navLines.sumOf { it.net.toBigDecimal() }.toPlainString(), navLines.sumOf { it.vat!!.toBigDecimal() }.toPlainString())
        val xml = NavXml.purchase(number, day, navLines, listOf(summary))
        invoices.importFromSource(NavXml.source(xml), "test")
        settle()
        jdbc.sql("delete from invoice_vat_line where invoice_id = :id").param("id", id.value).update()
        aiLines.forEach { row ->
            jdbc
                .sql(
                    "insert into invoice_vat_line (${row.keys.joinToString()}) values (${row.keys.joinToString { ":$it" }})",
                ).params(row)
                .update()
        }
        jdbc
            .sql("update invoice set field_sources = field_sources || '{\"lines\":\"CLAUDE\"}' where id = :id")
            .param("id", id.value)
            .update()
        importAudits = count("audit_log", "action = 'INVOICE_LINES_FROM_NAV'")
        return id
    }

    private fun reading(
        number: String,
        day: String,
    ) = ExtractedInvoice(
        isInvoice = true,
        documentKind = "számla",
        supplierName = "Example Supplier Kft",
        supplierCountry = "HU",
        supplierTaxNumber = "11111111-2-42",
        customerName = "Saját EV",
        customerTaxNumbers = listOf(TestInvoices.OWN_TAX_NUMBER),
        invoiceNumber = number,
        issueDate = day,
        deliveryDate = day,
        currency = "HUF",
        vatLines = listOf(ExtractedVatLine(ratePercent = "27", net = "22000", vat = "5940", gross = "27940")),
        totalNet = "22000",
        totalVat = "5940",
        totalGross = "27940",
        vatCharged = true,
        goodsOrServices = "SERVICES",
    )

    private fun repair() {
        requests.request(REPAIR_JOB)
        settle()
    }

    /** The repair's audit entries: those after the NAV import that [damagedInvoice] made. */
    private fun repairAudits(id: InvoiceId? = null): Int =
        count("audit_log", "action = 'INVOICE_LINES_FROM_NAV'" + (id?.let { " and subject_id = '$it'" } ?: "")) - importAudits

    private var importAudits = 0

    private fun lines(id: InvoiceId) = InvoiceFields.string(invoices.get(id).lines)

    private fun version(id: InvoiceId): Int =
        jdbc
            .sql("select version from invoice where id = :id")
            .param("id", id.value)
            .query(Int::class.java)
            .single()

    @Test
    fun `an invoice stored with the AI's one line gets NAV's two lines, audited, and a second run changes nothing`() {
        val id = damagedInvoice("ES-2026/501", "2026-03-10")
        lines(id) shouldBe "0.27|22000|5940|27940"

        repair()

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|8500|2295|10795"
        invoices.get(id).fieldSources[InvoiceFields.LINES] shouldBe FieldSource.NAV
        invoices.get(id).lines.all { it.vatTreatment != null } shouldBe true
        repairAudits(id) shouldBe 1
        val after = version(id)

        clock.advance(Duration.ofMinutes(5))
        repair()

        version(id) shouldBe after
        repairAudits() shouldBe 1
    }

    @Test
    fun `lines the owner typed are left as they are`() {
        val id = damagedInvoice("ES-2026/502", "2026-03-11")
        jdbc
            .sql("update invoice set field_sources = field_sources || '{\"lines\":\"OWNER\"}' where id = :id")
            .param("id", id.value)
            .update()

        repair()

        lines(id) shouldBe "0.27|22000|5940|27940"
        repairAudits() shouldBe 0
    }

    @Test
    fun `a repaired invoice in a submitted return asks for a self-revision and leaves the submitted return as it was`() {
        // The AI misread the second item: NAV's lines carry 270 more VAT, which the submitted return lacks.
        val id = damagedInvoice("ES-2026/503", "2026-11-03", listOf(Line("13500", vat = "3645"), Line("9500", vat = "2565")))
        requests.request(FILINGS_REFRESH_JOB)
        settle()
        val november = filings.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()
        jdbc
            .sql(
                "update filing set state = 'SUBMITTED', approved_at = now(), submitted_at = now(), " +
                    "submission_ref = '26-0001' where id = :id",
            ).param("id", november.id.value)
            .update()

        repair()

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|9500|2565|12065"
        count("alert", "code = 'SELF_REVISION_NEEDED'") shouldBe 1
        count("filing", "id = '${november.id.value}' and state = 'SUBMITTED'") shouldBe 1
    }

    @Test
    fun `an invoice whose NAV XML is gone keeps its lines and is named in an alert`() {
        val id = damagedInvoice("ES-2026/504", "2026-03-12")
        jdbc.sql("update invoice set nav_xml_key = 'nav-xml/2026/03/missing.xml' where id = :id").param("id", id.value).update()

        repair()

        lines(id) shouldBe "0.27|22000|5940|27940"
        jdbc
            .sql("select message || ' ' || details::text from alert where code = 'NAV_LINES_REPAIR'")
            .query(String::class.java)
            .single() shouldContain "ES-2026/504"
    }

    private companion object {
        const val REPAIR_JOB = "nav-lines-repair"
        const val FILINGS_REFRESH_JOB = "filings-refresh"
    }
}
