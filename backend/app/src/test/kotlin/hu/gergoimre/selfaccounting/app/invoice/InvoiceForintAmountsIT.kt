package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedVatLine
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.fx.api.FxRateService
import hu.gergoimre.selfaccounting.app.fx.internal.MnbRate
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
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
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * A foreign-currency invoice's forint amounts follow the rule its VAT return converts by: the MNB
 * rate of the Áfa tv. 80. § (1) day, which the supply-date rule decides. A forint amount nobody can
 * know yet stays empty, and the partner figures leave it out and say so instead of counting it as 0.
 * Every supplier, number and rate here is invented.
 */
class InvoiceForintAmountsIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired
    lateinit var extraction: ExtractionService

    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var fx: FxRateService

    /** An invented Irish cloud provider's usage invoice for October, issued 2 November, due 16 November. */
    private val octoberUsage =
        ExtractedInvoice(
            isInvoice = true,
            documentKind = "invoice",
            supplierName = "Example Cloud Ltd",
            supplierCountry = "IE",
            supplierEuVatNumber = "IE1234567X",
            customerName = "Saját EV",
            customerTaxNumbers = listOf("HU12345676"),
            invoiceNumber = "INV-0042",
            issueDate = "2026-11-02",
            paymentDueDate = "2026-11-16",
            currency = "EUR",
            vatLines = listOf(ExtractedVatLine(ratePercent = null, net = "40", vat = "0", gross = "40")),
            totalNet = "40",
            totalVat = "0",
            totalGross = "40",
            vatCharged = false,
            goodsOrServices = "SERVICES",
            billingKind = "PERIODIC",
            billingPeriodStart = "2026-10-01",
            billingPeriodEnd = "2026-10-31",
        )

    /** The same provider's next invoice, read without saying what it bills: its 80. § day is unknown. */
    private val unknownKind =
        octoberUsage.copy(
            invoiceNumber = "INV-0043",
            issueDate = "2026-12-01",
            paymentDueDate = "2026-12-15",
            billingKind = null,
            billingPeriodStart = null,
            billingPeriodEnd = null,
        )

    /** Invented MNB EUR rates: the issue day and the due day of [octoberUsage] differ, so the rule shows. */
    private val published =
        listOf(
            MnbRate(LocalDate.parse("2026-11-02"), "EUR", 1, bd("380.00")),
            MnbRate(LocalDate.parse("2026-11-16"), "EUR", 1, bd("390.00")),
        )

    @BeforeEach
    fun setUp() {
        `when`(extractor.enabled).thenReturn(true)
        `when`(mnb.getExchangeRates(anyArg(), anyArg(), anyArg())).thenAnswer { call ->
            val from = call.getArgument<LocalDate>(0)
            val to = call.getArgument<LocalDate>(1)
            published.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }
        }
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    /** Mockito's matchers return null; a generic return type keeps Kotlin from null-checking it at the call site. */
    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    /** The invoice [reading] makes of an uploaded document. */
    private fun readInvoice(reading: ExtractedInvoice): Invoice {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading)
        mockMvc.multipart("/api/v1/documents") {
            idempotencyKey()
            file(
                MockMultipartFile(
                    "files",
                    "${reading.invoiceNumber}.pdf",
                    "application/pdf",
                    TestMails.PDF + reading.invoiceNumber!!.toByteArray(),
                ),
            )
        }
        extraction.processPending()
        return invoices.get(InvoiceId(idOf(checkNotNull(reading.invoiceNumber))))
    }

    private fun idOf(number: String): UUID =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()

    private fun ratesPublished() = fx.backfill(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-11-30"))

    private fun read(url: String) =
        json.mapper.readTree(
            mockMvc
                .get(url)
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    private fun Money?.forints(): BigDecimal? = this?.amount?.stripTrailingZeros()

    @Test
    fun `a foreign supplier's periodic invoice is in forints at the MNB rate of its issue day, as its VAT return converts it`() {
        ratesPublished()

        val invoice = readInvoice(octoberUsage)

        // 58. § (1a) b): the supply date is the due day; 80. § (1) b): a periodic supply converts at the issue day's rate.
        invoice.grossHuf.forints() shouldBe bd(15_200).stripTrailingZeros()
        invoice.netHuf.forints() shouldBe bd(15_200).stripTrailingZeros()
        invoice.lines
            .single()
            .netHuf
            .forints() shouldBe bd(15_200).stripTrailingZeros()
    }

    @Test
    fun `an invoice read before MNB published its rate gets its forint amounts once the rate arrives`() {
        val invoice = readInvoice(octoberUsage)
        invoice.grossHuf shouldBe null

        fx.fillMissing()
        settle()

        invoices.get(invoice.id).grossHuf.forints() shouldBe bd(15_200).stripTrailingZeros()
    }

    @Test
    fun `correcting a date the rate day depends on converts the invoice again`() {
        ratesPublished()
        val invoice = readInvoice(octoberUsage)
        val url = "/api/v1/invoices/${invoice.id}"

        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{"issueDate":"2026-11-16"}"""
            }.andExpect { status { isOk() } }

        val corrected = invoices.get(invoice.id)
        corrected.grossHuf.forints() shouldBe bd(15_600).stripTrailingZeros()
        corrected.lines
            .single()
            .netHuf
            .forints() shouldBe bd(15_600).stripTrailingZeros()
    }

    @Test
    fun `an invoice whose billing kind is read later gets its forint amounts, lines included`() {
        ratesPublished()
        val invoice = readInvoice(octoberUsage.copy(billingKind = null, billingPeriodStart = null, billingPeriodEnd = null))
        invoice.grossHuf shouldBe null
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(octoberUsage)

        awaitRun(mockMvc.post("/api/v1/jobs/billing-backfill/run") { idempotencyKey() }) shouldBe RunOutcome.SUCCEEDED

        val read = invoices.get(invoice.id)
        read.grossHuf.forints() shouldBe bd(15_200).stripTrailingZeros()
        read.lines
            .single()
            .netHuf
            .forints() shouldBe bd(15_200).stripTrailingZeros()
    }

    @Test
    fun `invoices stored without forint amounts get them from the backfill job`() {
        ratesPublished()
        val invoice = readInvoice(octoberUsage)
        jdbc.sql("update invoice set net_huf = null, vat_huf = null, gross_huf = null").update()
        jdbc.sql("update invoice_vat_line set net_huf = null, vat_huf = null").update()

        awaitRun(mockMvc.post("/api/v1/jobs/invoice-forints/run") { idempotencyKey() }) shouldBe RunOutcome.SUCCEEDED

        invoices.get(invoice.id).grossHuf.forints() shouldBe bd(15_200).stripTrailingZeros()
    }

    @Test
    fun `an invoice whose forint amount is unknown is left out of the top suppliers, and the list says so`() {
        ratesPublished()
        invoices.importFromSource(TestInvoices.purchase("HK-1", "2026-10-05", 10_000, 2_700, supplier = "Hosting Kft"), "test")
        readInvoice(octoberUsage)
        val unknown = readInvoice(unknownKind)
        unknown.grossHuf shouldBe null

        val top = read("/api/v1/partners/top?year=2026&direction=PURCHASE&limit=5")

        val listed = top["partners"]
        (0 until listed.size()).map { listed[it]["displayName"].asString() } shouldBe listOf("Example Cloud Ltd", "Hosting Kft")
        val cloud = listed[0]["yearToDate"]
        BigDecimal(cloud["purchasesGross"]["amount"].asString()).compareTo(bd(15_200)) shouldBe 0
        cloud["purchasesUnconverted"].asInt() shouldBe 1
        top["unconverted"].asInt() shouldBe 1
    }
}
