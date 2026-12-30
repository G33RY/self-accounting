package hu.gergoimre.selfaccounting.app.extraction

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedVatLine
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.ImportOutcome
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.multipart
import java.time.Duration
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture

class ExtractionIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired
    lateinit var extraction: ExtractionService

    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var review: hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceReview

    private val read =
        ExtractedInvoice(
            isInvoice = true,
            documentKind = "számla",
            supplierName = "Hosting Kft",
            supplierCountry = "HU",
            supplierTaxNumber = "11111111-2-42",
            customerName = "Saját EV",
            customerTaxNumbers = listOf("12345676-1-42"),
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

    private fun upload() =
        mockMvc.multipart("/api/v1/documents") {
            idempotencyKey()
            file(MockMultipartFile("files", "hk.pdf", "application/pdf", TestMails.PDF))
        }

    @Test
    fun `a read invoice becomes a purchase draft awaiting review with HUF amounts`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(read)
        upload()

        extraction.processPending()

        val invoice = invoices.get(InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single()))
        invoice.status shouldBe InvoiceStatus.NEEDS_REVIEW
        invoice.direction shouldBe InvoiceDirection.INBOUND
        invoice.issueDate shouldBe LocalDate.parse("2026-11-05")
        invoice.lines
            .single()
            .vatRate!!
            .compareTo(bd("0.27")) shouldBe 0
        invoice.lines
            .single()
            .netHuf!!
            .amount
            .compareTo(bd(10_000)) shouldBe 0
        count("document", "status = 'EXTRACTED'") shouldBe 1
    }

    @Test
    fun `the same invoice later found in NAV is not duplicated`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(read)
        upload()
        extraction.processPending()

        val nav = TestInvoices.purchase("HK 2026/77", "2026-11-05", 10_000, 2_700)

        invoices.importFromSource(nav, "test") shouldBe ImportOutcome.EXISTING
        count("invoice") shouldBe 1
        count("invoice", "nav_invoice_number = 'HK 2026/77'") shouldBe 1
    }

    @Test
    fun `an EU invoice's printed VAT numbers go to the EU fields and the owner is recognised by HU + törzsszám`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(
            read.copy(
                supplierName = "Example AI Ltd",
                supplierCountry = "IE",
                supplierTaxNumber = "IE 9876543WX",
                supplierEuVatNumber = null,
                customerTaxNumbers = listOf("HU12345676"),
                currency = "EUR",
                vatLines = listOf(ExtractedVatLine(ratePercent = null, net = "90", vat = "0", gross = "90")),
                totalNet = "90",
                totalVat = "0",
                totalGross = "90",
                vatCharged = false,
            ),
        )
        upload()

        extraction.processPending()

        val invoice = invoices.get(InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single()))
        invoice.direction shouldBe InvoiceDirection.INBOUND
        invoice.supplierTaxNumber shouldBe null
        invoice.supplierEuVatNumber shouldBe "IE9876543WX"
        invoice.customerTaxNumber shouldBe null
        invoice.customerEuVatNumber shouldBe "HU12345676"
        val codes = review.checks(invoice).map { it.code }
        codes.contains("HU_TAX_NUMBER_FORMAT") shouldBe false
        codes.contains("NOT_ADDRESSED_TO_OWNER") shouldBe false
    }

    @Test
    fun `what a foreign invoice bills, its period and its payment day are read with it`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(
            read.copy(
                supplierName = "Example Cloud Ltd",
                supplierCountry = "IE",
                supplierTaxNumber = "IE1234567X",
                customerTaxNumbers = listOf("HU12345676"),
                deliveryDate = null,
                issueDate = "2026-11-02",
                paymentDueDate = "2026-11-16",
                currency = "EUR",
                vatLines = listOf(ExtractedVatLine(ratePercent = null, net = "40", vat = "0", gross = "40")),
                totalNet = "40",
                totalVat = "0",
                totalGross = "40",
                billingKind = "PERIODIC",
                billingPeriodStart = "2026-10-01",
                billingPeriodEnd = "2026-10-31",
                paidDate = "2026-11-03",
                fieldConfidence = mapOf("billingKind" to bd("0.9")),
            ),
        )
        upload()

        extraction.processPending()

        val invoice = invoices.get(InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single()))
        invoice.billingKind shouldBe BillingKind.PERIODIC
        invoice.billingPeriodStart shouldBe LocalDate.parse("2026-10-01")
        invoice.billingPeriodEnd shouldBe LocalDate.parse("2026-10-31")
        invoice.paidDate shouldBe LocalDate.parse("2026-11-03")
        invoice.fieldSources["billingKind"] shouldBe FieldSource.CLAUDE
        invoice.extractionMeta?.confidence?.get("billingKind") shouldBe bd("0.9")
    }

    @Test
    fun `a period read as a calendar month covers that month's first and last day`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(
            read.copy(billingKind = "PERIODIC", billingPeriodStart = "2026-02", billingPeriodEnd = "2026-02"),
        )
        upload()

        extraction.processPending()

        val invoice = invoices.get(InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single()))
        invoice.billingPeriodStart shouldBe LocalDate.parse("2026-02-01")
        invoice.billingPeriodEnd shouldBe LocalDate.parse("2026-02-28")
        invoice.extractionMeta?.unreadable shouldBe emptyList()
    }

    @Test
    fun `a billing kind the reading does not name stays unknown`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(read.copy(billingKind = "MONTHLY", paidDate = "3 Nov"))
        upload()

        extraction.processPending()

        val invoice = invoices.get(InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single()))
        invoice.billingKind shouldBe null
        invoice.paidDate shouldBe null
        invoice.extractionMeta?.unreadable shouldBe listOf("billingKind", "paidDate")
    }

    @Test
    fun `an invoice with the owner's HU EU VAT number on the seller's side is a sale`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(
            read.copy(
                supplierName = "Saját EV",
                supplierTaxNumber = null,
                supplierEuVatNumber = "HU 12345676",
                customerTaxNumbers = listOf("11111111-2-42"),
            ),
        )
        upload()

        extraction.processPending()

        invoices.get(InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())).direction shouldBe
            InvoiceDirection.OUTBOUND
    }

    @Test
    fun `after three failed reads at the policy's times the owner is asked to enter the invoice by hand`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenThrow(ExtractionException("overloaded"))
        upload()

        // Policy `extraction`: 3 attempts (app.anthropic.max-attempts), 2 min first, doubling.
        extraction.processPending().failed shouldBe 1
        count("document", "attempts = 1 and next_attempt_at = '${clock.instant().plusSeconds(120)}'") shouldBe 1
        clock.advance(Duration.ofSeconds(119))
        extraction.processPending().processed shouldBe 0
        clock.advance(Duration.ofSeconds(1))
        extraction.processPending().failed shouldBe 1
        clock.advance(Duration.ofMinutes(4))
        extraction.processPending().failed shouldBe 1

        count("document", "status = 'EXTRACTION_FAILED' and attempts = 3 and next_attempt_at is null") shouldBe 1
        count("question", "kind = 'MANUAL_ENTRY'") shouldBe 1
        count("alert", "code = 'EXTRACTION_FAILED'") shouldBe 1
        clock.advance(Duration.ofDays(1))
        extraction.processPending().processed shouldBe 0
    }

    @Test
    fun `two sweeps at once never take the same document`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(read)
        upload()

        val runs = (1..2).map { CompletableFuture.supplyAsync { extraction.processPending().processed } }.map { it.join() }

        runs.sum() shouldBe 1
        count("invoice") shouldBe 1
    }

    @Test
    fun `a document that is not an invoice is set aside when the owner says so`() {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg()))
            .thenReturn(ExtractedInvoice(isInvoice = false, documentKind = "díjbekérő"))
        upload()
        extraction.processPending()
        val question = jdbc.sql("select id from question where kind = 'DOCUMENT_NOT_INVOICE'").query(UUID::class.java).single()

        mockMvcAnswer(question, "IGNORE")

        count("document", "status = 'IGNORED'") shouldBe 1
        count("invoice") shouldBe 0
    }

    private fun mockMvcAnswer(
        question: UUID,
        answer: String,
    ) {
        mockMvc
            .perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post("/api/v1/questions/$question/answer")
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("""{"answer":"$answer"}"""),
            ).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                    .status()
                    .isOk,
            )
        settle()
    }
}
