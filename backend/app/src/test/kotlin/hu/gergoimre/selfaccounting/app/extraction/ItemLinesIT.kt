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
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.SourceVatLine
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.hamcrest.Matchers.hasItem
import org.hamcrest.Matchers.not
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
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * "also fix the ai scanner to add each line seperatly": the AI reads every item of an invoice as a line of
 * its own, as NAV lists them, and checks the items against the printed VAT summary. Invented invoices.
 */
class ItemLinesIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired lateinit var extraction: ExtractionService

    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var filings: Filings

    @Autowired lateinit var requests: JobRequests

    /** A purchase of two 27% items, each printing its VAT, and the VAT summary of both. */
    private val purchase =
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
            vatLines =
                listOf(
                    ExtractedVatLine(description = "Webtárhely", ratePercent = "27", net = "13500", vat = "3645", gross = "17145"),
                    ExtractedVatLine(description = "Domain", ratePercent = "27", net = "8500", vat = "2295", gross = "10795"),
                ),
            vatSummary = listOf(ExtractedVatLine(ratePercent = "27", net = "22000", vat = "5940", gross = "27940")),
            totalNet = "22000",
            totalVat = "5940",
            totalGross = "27940",
            vatCharged = true,
            goodsOrServices = "SERVICES",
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

    private fun extracted(reading: ExtractedInvoice): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading)
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()
                file(MockMultipartFile("files", "items.pdf", "application/pdf", TestMails.PDF))
            }.andExpect { status { isOk() } }
        extraction.processPending()
        return InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
    }

    private fun confirm(id: InvoiceId) =
        mockMvc.post("/api/v1/invoices/$id/confirm") {
            idempotencyKey()
            ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
            contentType = MediaType.APPLICATION_JSON
            content = "{}"
        }

    private fun lines(id: InvoiceId) = InvoiceFields.string(invoices.get(id).lines)

    @Test
    fun `two items at the same rate are two lines, each with its description`() {
        val id = extracted(purchase)

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|8500|2295|10795"
        invoices.get(id).lines.map { it.description } shouldBe listOf("Webtárhely", "Domain")
        confirm(id).andExpect { status { isOk() } }
    }

    @Test
    fun `items that print no VAT of their own share the rate's printed VAT by their net, as NAV's lines do`() {
        val id =
            extracted(
                purchase.copy(
                    vatLines =
                        listOf(
                            ExtractedVatLine(description = "Webtárhely", ratePercent = "27", net = "13500"),
                            ExtractedVatLine(description = "Domain", ratePercent = "27", net = "8500"),
                        ),
                ),
            )

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|8500|2295|10795"
    }

    @Test
    fun `items that do not add up to the printed VAT summary stop the confirm and say so, and nothing is guessed`() {
        val id =
            extracted(
                purchase.copy(
                    vatLines =
                        listOf(
                            ExtractedVatLine(description = "Webtárhely", ratePercent = "27", net = "13500", vat = "3645", gross = "17145"),
                            ExtractedVatLine(description = "Domain", ratePercent = "27", net = "8000", vat = "2160", gross = "10160"),
                        ),
                ),
            )

        lines(id) shouldBe "0.27|13500|3645|17145; 0.27|8000|2160|10160"
        mockMvc.get("/api/v1/invoices/$id") { header("Accept-Language", "en") }.andExpect {
            jsonPath("$.checks[?(@.code == 'READ_LINES_DISAGREE_WITH_VAT_SUMMARY')].blocking") { value(hasItem(true)) }
            jsonPath("$.checks[?(@.code == 'READ_LINES_DISAGREE_WITH_VAT_SUMMARY')].message") {
                value(
                    hasItem(
                        "The lines read at 27% add up to HUF\u00A021,500 net and HUF\u00A05,805 VAT, but the invoice's VAT summary " +
                            "prints HUF\u00A022,000 net and HUF\u00A05,940 VAT. Check the lines against the document.",
                    ),
                )
            }
        }
        confirm(id).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("error.invoice.blockingChecks") }
        }
    }

    @Test
    fun `a sale of two 27 percent items and one 5 percent item counts each rate in full in the VAT return`() {
        val id =
            extracted(
                purchase.copy(
                    supplierName = "Saját EV",
                    supplierTaxNumber = TestInvoices.OWN_TAX_NUMBER,
                    customerName = "Example Customer Kft",
                    customerTaxNumbers = listOf("87654323-2-42"),
                    invoiceNumber = "SE-2026/12",
                    vatLines =
                        listOf(
                            ExtractedVatLine(
                                description = "Tanácsadás",
                                ratePercent = "27",
                                net = "100000",
                                vat = "27000",
                                gross = "127000",
                            ),
                            ExtractedVatLine(description = "Oktatás", ratePercent = "27", net = "200000", vat = "54000", gross = "254000"),
                            ExtractedVatLine(description = "Könyv", ratePercent = "5", net = "40000", vat = "2000", gross = "42000"),
                        ),
                    vatSummary =
                        listOf(
                            ExtractedVatLine(ratePercent = "27", net = "300000", vat = "81000", gross = "381000"),
                            ExtractedVatLine(ratePercent = "5", net = "40000", vat = "2000", gross = "42000"),
                        ),
                    totalNet = "340000",
                    totalVat = "83000",
                    totalGross = "423000",
                ),
            )
        confirm(id).andExpect { status { isOk() } }
        invoices.get(id).lines.map { it.vatTreatment?.name } shouldBe List(3) { "DOMESTIC_SALE" }

        requests.request(FILINGS_REFRESH_JOB)
        settle()

        val november =
            json.mapper.convertValue(
                filings.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first().result["vat"],
                VatResultSnapshot::class.java,
            )
        november.rows
            .getValue("07")
            .base
            .compareTo(BigDecimal("300")) shouldBe 0
        november.rows
            .getValue("07")
            .tax
            .compareTo(BigDecimal("81")) shouldBe 0
        november.rows
            .getValue("05")
            .base
            .compareTo(BigDecimal("40")) shouldBe 0
        november.rows
            .getValue("05")
            .tax
            .compareTo(BigDecimal("2")) shouldBe 0
    }

    @Test
    fun `NAV's report of the same two items finds the AI's lines alike and leaves them`() {
        val id = extracted(purchase)
        confirm(id).andExpect { status { isOk() } }
        val nav =
            TestInvoices.purchase("ES-2026/415", "2026-11-05", 22_000, 5_940, supplier = "Example Supplies Kft").copy(
                lines =
                    listOf(
                        SourceVatLine(
                            1,
                            "Webtárhely",
                            bd("0.27"),
                            bd(13_500),
                            bd(3_645),
                            bd(13_500),
                            bd(3_645),
                            supplyKind = SupplyKind.SERVICE,
                        ),
                        SourceVatLine(2, "Domain", bd("0.27"), bd(8_500), bd(2_295), bd(8_500), bd(2_295), supplyKind = SupplyKind.SERVICE),
                    ),
            )

        invoices.importFromSource(nav, "test")

        count("audit_log", "action = 'INVOICE_LINES_FROM_NAV'") shouldBe 0
        mockMvc.get("/api/v1/invoices/$id").andExpect {
            jsonPath("$.checks[?(@.code == 'DIFFERS_FROM_NAV')].field") { value(not(hasItem(org.hamcrest.Matchers.startsWith("lines")))) }
        }
    }

    private companion object {
        const val FILINGS_REFRESH_JOB = "filings-refresh"
    }
}
