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
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.hamcrest.Matchers.hasItem
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.util.UUID

class InvoiceReviewIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired lateinit var extraction: ExtractionService

    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var filings: FilingService

    @Autowired lateinit var filingRepo: Filings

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

    private fun extracted(reading: ExtractedInvoice): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading)
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()
                file(MockMultipartFile("files", "hk.pdf", "application/pdf", TestMails.PDF))
            }.andExpect { status { isOk() } }
        extraction.processPending()
        return InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
    }

    private fun confirm(
        id: InvoiceId,
        body: String,
    ) = mockMvc.post("/api/v1/invoices/$id/confirm") {
        idempotencyKey()
        ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))

        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    @Test
    fun `an invoice whose sums do not add up is refused on confirm unless overridden with a reason`() {
        val id = extracted(read.copy(totalGross = "12800"))

        mockMvc.get("/api/v1/invoices/$id").andExpect {
            jsonPath("$.verification") { value("AI_UNVERIFIED") }
            jsonPath("$.provenance.grossAmount.source") { value("CLAUDE") }
            jsonPath("$.provenance.grossAmount.value") { value("12800") }
            jsonPath("$.checks[*].code") { value(hasItem("NET_PLUS_VAT_NOT_GROSS")) }
            jsonPath("$.checks[?(@.code == 'NET_PLUS_VAT_NOT_GROSS')].blocking") { value(hasItem(true)) }
        }

        confirm(id, "{}").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("error.invoice.blockingChecks") }
        }
        confirm(id, """{"override":true}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.invoice.overrideNeedsReason") }
        }
        invoices.get(id).verification shouldBe Verification.AI_UNVERIFIED

        confirm(id, """{"override":true,"reason":"the paper invoice rounds the total up"}""").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("CONFIRMED") }
            jsonPath("$.verification") { value("OWNER_VERIFIED") }
        }
        count(
            "audit_log",
            "action = 'INVOICE_CONFIRM_OVERRIDE' and details->>'overrideReason' = 'the paper invoice rounds the total up'",
        ) shouldBe
            1
    }

    @Test
    fun `a clean invoice is confirmed in one step and leaves the unverified list and count`() {
        val id = extracted(read)
        mockMvc.get("/api/v1/invoices?verification=AI_UNVERIFIED").andExpect { jsonPath("$.items.length()") { value(1) } }
        mockMvc.get("/api/v1/dashboard").andExpect {
            jsonPath("$.invoicesToCheckAiRead") { value(1) }
            // Counted once although it also needs review.
            jsonPath("$.invoicesToCheck") { value(1) }
        }

        confirm(id, "{}").andExpect {
            status { isOk() }
            jsonPath("$.verification") { value("OWNER_VERIFIED") }
            jsonPath("$.checks.length()") { value(0) }
        }

        mockMvc.get("/api/v1/invoices?verification=AI_UNVERIFIED").andExpect { jsonPath("$.items.length()") { value(0) } }
        mockMvc.get("/api/v1/invoices?verification=OWNER_VERIFIED").andExpect { jsonPath("$.items[0].id") { value(id.toString()) } }
        mockMvc.get("/api/v1/dashboard").andExpect { jsonPath("$.invoicesToCheckAiRead") { value(0) } }
    }

    @Test
    fun `when NAV reports the invoice, NAV's amount replaces a misread one and the invoice counts as verified`() {
        val id = extracted(read.copy(totalGross = "12070"))

        invoices.importFromSource(TestInvoices.purchase("HK 2026/77", "2026-11-05", 10_000, 2_700), "test")

        val invoice = invoices.get(id)
        invoice.grossAmount!!.compareTo(java.math.BigDecimal(12_700)) shouldBe 0
        invoice.verification shouldBe Verification.NAV_VERIFIED
        mockMvc.get("/api/v1/invoices/$id").andExpect {
            jsonPath("$.provenance.grossAmount.source") { value("NAV") }
            jsonPath("$.provenance.grossAmount.navValue") { value("12700") }
            jsonPath("$.findings[?(@.field == 'grossAmount')].code") { value(hasItem("NAV_VALUE_USED")) }
            jsonPath("$.checks[*].code") { value(org.hamcrest.Matchers.not(hasItem("NET_PLUS_VAT_NOT_GROSS"))) }
        }
    }

    @Test
    fun `a re-extraction with a hint proposes the differences, and accepting it keeps what the owner typed`() {
        val id = extracted(read.copy(invoiceNumber = "HK 2026/7"))
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"supplierName":"Hosting Kft. (owner)"}"""
            }.andExpect { status { isOk() } }
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(read)

        val proposal =
            mockMvc
                .post("/api/v1/invoices/$id/re-extract") {
                    idempotencyKey()

                    contentType = MediaType.APPLICATION_JSON
                    content = """{"hint":"the number is top right"}"""
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.hint") { value("the number is top right") }
                    jsonPath("$.changes[?(@.field == 'invoiceNumber')].proposed") { value(hasItem("HK 2026/77")) }
                    jsonPath("$.changes[?(@.field == 'invoiceNumber')].kept") { value(hasItem(false)) }
                    jsonPath("$.changes[?(@.field == 'supplierName')].kept") { value(hasItem(true)) }
                }.andReturn()
                .response.contentAsString
                .let { json.mapper.readTree(it)["id"].asString() }
        verify(extractor).extract(anyArg(), anyArg(), ArgumentMatchers.eq("the number is top right"))
        // Nothing changes until it is accepted.
        invoices.get(id).invoiceNumber shouldBe "HK 2026/7"

        mockMvc
            .post("/api/v1/invoices/$id/proposals/$proposal/accept") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.invoice.invoiceNumber") { value("HK 2026/77") }
                jsonPath("$.invoice.supplierName") { value("Hosting Kft. (owner)") }
                jsonPath("$.taken") { value(hasItem("invoiceNumber")) }
                jsonPath("$.skipped") { value(hasItem("supplierName")) }
            }
        mockMvc
            .post("/api/v1/invoices/$id/proposals/$proposal/accept") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("error.reextract.alreadyAccepted") }
            }
    }

    @Test
    fun `checks are worded in the requested language`() {
        val id = extracted(read.copy(totalGross = "12800"))

        val hu =
            mockMvc
                .get("/api/v1/invoices/$id") { header("Accept-Language", "hu") }
                .andReturn()
                .response.contentAsString
        val en =
            mockMvc
                .get("/api/v1/invoices/$id") { header("Accept-Language", "en") }
                .andReturn()
                .response.contentAsString

        hu shouldContain "nem egyezik a bruttóval"
        en shouldContain "does not equal the gross"
        en.contains("nem egyezik") shouldBe false
    }

    @Test
    fun `a return built on an unverified invoice names it and refuses approval until it is reviewed`() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
        val id = extracted(read)
        filings.refreshAll()
        val november = filingRepo.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()

        mockMvc.get("/api/v1/filings/${november.id}").andExpect {
            jsonPath("$.unverifiedInvoiceIds[0]") { value(id.toString()) }
            jsonPath("$.inputInvoices[0].id") { value(id.toString()) }
            jsonPath("$.inputInvoices[0].verification") { value("AI_UNVERIFIED") }
            jsonPath("$.inputInvoices[0].link") { value(org.hamcrest.Matchers.endsWith("/documents/invoice/$id")) }
            jsonPath("$.issues[?(@.code == 'INVOICE_NOT_REVIEWED')].params.invoiceIds[0]") { value(hasItem(id.toString())) }
        }
        mockMvc
            .post("/api/v1/filings/${november.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${november.id}"))
            }.andExpect { status { isConflict() } }
    }

    /** The owner's words: the Overview's "11 invoices to check" opened an empty list; link and list use one rule. */
    @Test
    fun `the invoices the Overview counts to check are exactly the ones its list shows`() {
        invoices.importFromSource(TestInvoices.sale("E-2026-91", "2026-12-01", 10_000, 2_700), "system")
        invoices.importFromSource(TestInvoices.sale("E-2026-92", "2026-12-02", 10_000, 2_700), "system")
        // Checked by the owner, but its VAT treatment still waits for a decision: one to check.
        jdbc
            .sql(
                "update invoice set status = 'CONFIRMED', verification = 'OWNER_VERIFIED', classification_status = 'NEEDS_REVIEW' " +
                    "where invoice_number = 'E-2026-91'",
            ).update()
        jdbc
            .sql(
                "update invoice set status = 'CONFIRMED', verification = 'OWNER_VERIFIED', classification_status = 'CONFIRMED' " +
                    "where invoice_number = 'E-2026-92'",
            ).update()

        mockMvc.get("/api/v1/dashboard").andExpect { jsonPath("$.invoicesToCheck") { value(1) } }
        mockMvc.get("/api/v1/invoices?toCheck=true").andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(1) }
            jsonPath("$.items[0].invoiceNumber") { value("E-2026-91") }
        }
    }
}
