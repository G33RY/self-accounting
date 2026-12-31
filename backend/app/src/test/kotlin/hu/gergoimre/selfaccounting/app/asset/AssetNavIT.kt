package hu.gergoimre.selfaccounting.app.asset

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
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
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.SourceVatLine
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.util.UUID

/**
 * NAV's lines replace the lines the AI read from an invoice's PDF ([hu.gergoimre.selfaccounting.app.invoice.NavLinesIT]).
 * An asset link goes with the line NAV reports with the same figures; one NAV has no such line for is never dropped
 * in silence: the asset keeps it as a lost link and the invoice's return waits for the owner. Every document here
 * is invented.
 */
class AssetNavIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired lateinit var extraction: ExtractionService

    @Autowired lateinit var invoices: InvoiceService

    /** The AI's reading of an invented purchase: a laptop and a bag. */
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
            vatLines =
                listOf(
                    ExtractedVatLine(ratePercent = "27", net = "13500", vat = "3645", gross = "17145"),
                    ExtractedVatLine(ratePercent = "27", net = "9000", vat = "2430", gross = "11430"),
                ),
            totalNet = "22500",
            totalVat = "6075",
            totalGross = "28575",
            vatCharged = true,
            goodsOrServices = "GOODS",
        )

    /** NAV's report of the same invoice: the first line as read, the second with other figures. */
    private val nav =
        TestInvoices
            .purchase("ES-2026/415", "2026-11-05", 22_000, 5_940, supplier = "Example Supplies Kft")
            .withLines(line(1, "Laptop", 13_500, 3_645), line(2, "Bag", 8_500, 2_295))

    @BeforeEach
    fun enable() {
        `when`(extractor.enabled).thenReturn(true)
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    private fun extracted(): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(read)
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

    private fun asset(
        invoiceId: InvoiceId,
        lineNo: Int,
        name: String,
    ): String =
        JsonPath.read(
            mockMvc
                .post("/api/v1/assets") {
                    idempotencyKey()
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"invoiceId":"$invoiceId","lineNo":$lineNo,"name":"$name","kind":"ASSET","inUseFrom":"2026-11"}"""
                }.andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString,
            "$.id",
        )

    private fun storedVat(periodStart: String): String {
        val id =
            jdbc
                .sql(
                    "select id from filing where kind = 'VAT_RETURN' and period_start = date '$periodStart' and state <> 'SUPERSEDED' " +
                        "order by version desc limit 1",
                ).query(UUID::class.java)
                .single()
        return mockMvc
            .get("/api/v1/filings/$id")
            .andReturn()
            .response.contentAsString
    }

    @Test
    fun `a link goes with NAV's line of the same figures, and one NAV has no line for is kept as lost until the owner settles it`() {
        val id = extracted()
        confirm(id)
        val laptop = asset(id, 1, "Laptop")
        val bag = asset(id, 2, "Bag")

        invoices.importFromSource(nav, "test")
        settle()

        mockMvc.get("/api/v1/invoices/$id").andExpect {
            jsonPath("$.lines[0].description") { value("Laptop") }
            jsonPath("$.lines[0].assetId") { value(laptop) }
            jsonPath("$.lines[1].assetId") { value(null) }
        }
        mockMvc.get("/api/v1/assets/$laptop").andExpect { jsonPath("$.lostLinks.length()") { value(0) } }
        mockMvc.get("/api/v1/assets/$bag").andExpect {
            jsonPath("$.lostLinks.length()") { value(1) }
            jsonPath("$.lostLinks[0].invoiceId") { value(id.toString()) }
            jsonPath("$.lostLinks[0].invoiceNumber") { value("ES-2026/415") }
            jsonPath("$.lostLinks[0].direction") { value("PURCHASE") }
            jsonPath("$.noLivePurchaseLine") { value(true) }
        }
        storedVat("2026-11-01") shouldContain "ASSET_LINK_LOST"
        count("asset", "true") shouldBe 2

        mockMvc.delete("/api/v1/assets/$bag/lost-links/${UUID.randomUUID()}").andExpect { status { isNotFound() } }
        mockMvc.delete("/api/v1/assets/$bag/lost-links/$id").andExpect { status { isOk() } }
        settle()
        storedVat("2026-11-01") shouldNotContain "ASSET_LINK_LOST"
        // Two assets created, and one lost link dismissed.
        count("audit_log", "subject_type = 'asset'") shouldBe 3
    }

    @Test
    fun `linking a line of the invoice to the asset again settles its lost link`() {
        val id = extracted()
        confirm(id)
        val bag = asset(id, 2, "Bag")

        invoices.importFromSource(nav, "test")
        settle()
        storedVat("2026-11-01") shouldContain "ASSET_LINK_LOST"

        mockMvc
            .post("/api/v1/assets/$bag/lines") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"invoiceId":"$id","lineNo":2}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.lostLinks.length()") { value(0) }
            }
        settle()
        storedVat("2026-11-01") shouldNotContain "ASSET_LINK_LOST"
    }

    @Test
    fun `a draft that NAV's report replaces keeps the links of lines NAV has with the same figures`() {
        val id = extracted()
        val laptop = asset(id, 1, "Laptop")
        val bag = asset(id, 2, "Bag")

        invoices.importFromSource(nav, "test")
        settle()

        mockMvc.get("/api/v1/invoices/$id").andExpect { jsonPath("$.lines[0].assetId") { value(laptop) } }
        mockMvc.get("/api/v1/assets/$bag").andExpect { jsonPath("$.lostLinks.length()") { value(1) } }
    }

    private companion object {
        fun line(
            no: Int,
            description: String,
            net: Long,
            vat: Long,
        ) = SourceVatLine(no, description, bd("0.27"), bd(net), bd(vat), bd(net), bd(vat), supplyKind = SupplyKind.GOODS)

        fun SourceInvoice.withLines(vararg lines: SourceVatLine) = copy(lines = lines.toList())
    }
}
