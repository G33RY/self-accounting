package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedVatLine
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.SourceVatLine
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import java.util.UUID

/** NAV's lines of an invoice the AI read from its PDF: they replace the AI's lines in full, unless the owner typed the lines. */
class NavLinesIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired lateinit var extraction: ExtractionService

    @Autowired lateinit var invoices: InvoiceService

    /** The AI's reading of an invented purchase: its two items folded into one 27% line. */
    private val read =
        ExtractedInvoice(
            isInvoice = true,
            documentKind = "számla",
            supplierName = "Example Supplies Kft",
            supplierCountry = "HU",
            supplierTaxNumber = "11111111-2-42",
            customerName = "Saját EV",
            customerTaxNumbers = listOf(TestInvoices.OWN_TAX_NUMBER),
            invoiceNumber = "ES-2026/415",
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

    /** NAV's report of the same invoice: two 27% items. */
    private val nav: SourceInvoice =
        TestInvoices
            .purchase("ES-2026/415", "2026-11-05", 22_000, 5_940, supplier = "Example Supplies Kft")
            .withLines(line(1, "Webtárhely", 13_500, 3_645), line(2, "Domain", 8_500, 2_295))

    @BeforeEach
    fun enable() {
        `when`(extractor.enabled).thenReturn(true)
    }

    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    private fun extracted(reading: ExtractedInvoice): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading)
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()
                file(MockMultipartFile("files", "es.pdf", "application/pdf", TestMails.PDF))
            }.andExpect { status { isOk() } }
        extraction.processPending()
        return InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
    }

    private fun confirm(id: InvoiceId) =
        mockMvc
            .post("/api/v1/invoices/$id/confirm") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isOk() } }

    private fun lines(id: InvoiceId) = InvoiceFields.string(invoices.get(id).lines)

    @Test
    fun `NAV's two lines replace the one line the AI read from a confirmed invoice's PDF`() {
        val id = extracted(read)
        confirm(id)

        invoices.importFromSource(nav, "test")

        val invoice = invoices.get(id)
        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|8500|2295|10795"
        invoice.lines.map { it.description } shouldBe listOf("Webtárhely", "Domain")
        invoice.fieldSources[InvoiceFields.LINES] shouldBe FieldSource.NAV
        invoice.lines.all { it.vatTreatment != null } shouldBe true
        count("audit_log", "action = 'INVOICE_LINES_FROM_NAV'") shouldBe 1
    }

    @Test
    fun `NAV's lines replace an unconfirmed reading's lines in full, a line NAV does not have is removed`() {
        val id =
            extracted(
                read.copy(
                    vatLines =
                        listOf(
                            ExtractedVatLine(ratePercent = "27", net = "13500", vat = "3645", gross = "17145"),
                            ExtractedVatLine(ratePercent = "27", net = "4000", vat = "1080", gross = "5080"),
                            ExtractedVatLine(ratePercent = "27", net = "4500", vat = "1215", gross = "5715"),
                        ),
                ),
            )

        invoices.importFromSource(nav, "test")

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|8500|2295|10795"
        invoices.get(id).fieldSources[InvoiceFields.LINES] shouldBe FieldSource.NAV
    }

    @Test
    fun `lines the owner typed stay when NAV reports the invoice, NAV's lines are kept next to them`() {
        val id = ownerTypedLines()
        confirm(id)

        invoices.importFromSource(nav, "test")

        val invoice = invoices.get(id)
        invoice.lines.map { it.description } shouldBe listOf("Owner's first", "Owner's second")
        invoice.fieldSources[InvoiceFields.LINES] shouldBe FieldSource.OWNER
        invoice.navValues?.get(InvoiceFields.LINES) shouldBe "0.27|13500|3645|17145; 0.27|8500|2295|10795"
    }

    @Test
    fun `lines the owner typed on an unconfirmed invoice stay too when NAV reports it`() {
        val id = ownerTypedLines()

        invoices.importFromSource(nav, "test")

        invoices.get(id).lines.map { it.description } shouldBe listOf("Owner's first", "Owner's second")
    }

    @Test
    fun `correcting NAV's lines asks for a reason naming them in the reader's language, a value only the AI read needs none`() {
        val id = extracted(read.copy(paymentDueDate = "2026-11-20"))
        confirm(id)
        invoices.importFromSource(nav, "test")

        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"paymentDueDate":"2026-11-21"}"""
            }.andExpect { status { isOk() } }

        val twoLines =
            """{"lines":[{"vatRate":"0.27","netAmount":"13500","vatAmount":"3645","grossAmount":"17145"},""" +
                """{"vatRate":"0.27","netAmount":"8000","vatAmount":"2160","grossAmount":"10160"}]}"""
        val refusal = { language: String ->
            mockMvc
                .patch("/api/v1/invoices/$id") {
                    ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                    header("Accept-Language", language)
                    contentType = MediaType.APPLICATION_JSON
                    content = twoLines
                }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("error.invoice.navCorrectionNeedsReason") }
                }.andReturn()
                .response.contentAsString
                .let { json.mapper.readTree(it)["detail"].asString() }
        }
        refusal("en") shouldBe
            "These fields come from NAV: VAT lines. To change them anyway, write the reason in the Reason field and save again."
        refusal("hu") shouldBe
            "Ezek a mezők a NAV-ból származnak: áfasorok. Ha mégis módosítod őket, írd be az indoklást az Indoklás mezőbe, " +
            "és mentsd újra."
    }

    @Test
    fun `the note that NAV's lines are used lists the lines in words, not in their stored form`() {
        val id = extracted(read)
        invoices.importFromSource(nav, "test")
        // The notes show while the invoice is under review; NAV's full report confirms it.
        jdbc.sql("update invoice set status = 'NEEDS_REVIEW' where id = :id").param("id", id.value).update()

        val note = { language: String ->
            mockMvc
                .get("/api/v1/invoices/$id") { header("Accept-Language", language) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
                .let { body ->
                    json.mapper
                        .readTree(body)["findings"]
                        .first { it["field"].asString() == InvoiceFields.LINES && it["code"].asString() == "NAV_VALUE_USED" }["message"]
                        .asString()
                }
        }
        note("en") shouldBe
            "NAV's VAT lines are used: 27%, net HUF\u00A013,500, VAT HUF\u00A03,645; 27%, net HUF\u00A08,500, VAT HUF\u00A02,295. " +
            "The document was read as: 27%, net HUF\u00A022,000, VAT HUF\u00A05,940."
        note("hu") shouldBe
            "Eltérés a NAV-tól (áfasorok): a NAV-os sorok érvényesek: " +
            "27%, nettó 13\u00A0500\u00A0Ft, áfa 3\u00A0645\u00A0Ft; 27%, nettó 8\u00A0500\u00A0Ft, áfa 2\u00A0295\u00A0Ft. " +
            "A dokumentumról ez lett kiolvasva: 27%, nettó 22\u00A0000\u00A0Ft, áfa 5\u00A0940\u00A0Ft."
    }

    @Test
    fun `the alert after correcting NAV's lines names them in words, not by their code`() {
        val id = extracted(read)
        invoices.importFromSource(nav, "test")

        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"lines":[{"vatRate":"0.27","netAmount":"13500","vatAmount":"3645","grossAmount":"17145"},""" +
                    """{"vatRate":"0.27","netAmount":"8000","vatAmount":"2160","grossAmount":"10160"}],"reason":"credit note pending"}"""
            }.andExpect { status { isOk() } }

        jdbc
            .sql("select message from alert where code = 'NAV_INVOICE_CORRECTED'")
            .query(String::class.java)
            .single() shouldBe
            "You corrected invoice ES-2026/415, which NAV holds (VAT lines; reason: credit note pending). NAV's original stays on " +
            "record: ask the issuer for a modifying invoice so NAV's data is right too."
    }

    private fun ownerTypedLines(): InvoiceId {
        val id = extracted(read)
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"lines":[""" +
                    """{"vatRate":"0.27","netAmount":"12000","vatAmount":"3240","grossAmount":"15240","description":"Owner's first"},""" +
                    """{"vatRate":"0.27","netAmount":"10000","vatAmount":"2700","grossAmount":"12700","description":"Owner's second"}]}"""
            }.andExpect { status { isOk() } }
        return id
    }

    private companion object {
        fun line(
            no: Int,
            description: String,
            net: Long,
            vat: Long,
        ) = SourceVatLine(no, description, bd("0.27"), bd(net), bd(vat), bd(net), bd(vat), supplyKind = SupplyKind.SERVICE)

        fun SourceInvoice.withLines(vararg lines: SourceVatLine) = copy(lines = lines.toList())
    }
}
