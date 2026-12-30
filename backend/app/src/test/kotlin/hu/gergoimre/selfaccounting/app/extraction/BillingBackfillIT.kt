package hu.gergoimre.selfaccounting.app.extraction

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedVatLine
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.extraction.internal.BillingBackfill
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.times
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
import java.time.LocalDate
import java.util.UUID

/**
 * Foreign invoices read before the billing kind was read get it from one more reading of their
 * document, without asking the owner (handoff "maximum automation"); every invoice here is invented.
 */
class BillingBackfillIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired
    lateinit var extraction: ExtractionService

    @Autowired
    lateinit var invoices: InvoiceService

    /** An invented Irish cloud provider's usage invoice, as read before billing kinds were read. */
    private val firstReading =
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
        )

    private val billingReading =
        firstReading.copy(
            billingKind = "PERIODIC",
            billingPeriodStart = "2026-10-01",
            billingPeriodEnd = "2026-10-31",
            paidDate = "2026-11-03",
        )

    @BeforeEach
    fun enable() {
        `when`(extractor.enabled).thenReturn(true)
    }

    /** Mockito's matchers return null; a generic return type keeps Kotlin from null-checking it at the call site. */
    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    /** The invoice [reading] makes of an uploaded document. */
    private fun readInvoice(reading: ExtractedInvoice): Invoice {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading)
        mockMvc.multipart("/api/v1/documents") {
            idempotencyKey()
            file(MockMultipartFile("files", "inv.pdf", "application/pdf", TestMails.PDF))
        }
        extraction.processPending()
        return invoices.get(InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single()))
    }

    private fun backfill(): RunOutcome =
        awaitRun(
            mockMvc.post("/api/v1/jobs/$JOB/run") {
                idempotencyKey()
            },
        )

    @Test
    fun `a foreign invoice read without its billing kind gets it from one more reading`() {
        val invoice = readInvoice(firstReading)
        invoice.billingKind shouldBe null
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(billingReading)

        backfill() shouldBe RunOutcome.SUCCEEDED

        val filled = invoices.get(invoice.id)
        filled.billingKind shouldBe BillingKind.PERIODIC
        filled.billingPeriodStart shouldBe LocalDate.parse("2026-10-01")
        filled.billingPeriodEnd shouldBe LocalDate.parse("2026-10-31")
        filled.paidDate shouldBe LocalDate.parse("2026-11-03")
        filled.fieldSources["billingKind"] shouldBe FieldSource.CLAUDE
        filled.invoiceNumber shouldBe "INV-0042"
        count("audit_log", "action = 'INVOICE_REEXTRACT_ACCEPT'") shouldBe 1
    }

    @Test
    fun `an invoice whose reading cannot tell what it bills is read once and stays flagged`() {
        val invoice = readInvoice(firstReading)

        backfill()
        backfill()

        invoices.get(invoice.id).billingKind shouldBe null
        verify(extractor, times(2)).extract(anyArg(), anyArg(), anyArg())
        invoices.awaitingReading() shouldBe listOf(invoice.id)
    }

    @Test
    fun `a value the owner set is kept, the others are filled`() {
        val invoice = readInvoice(firstReading)
        val url = "/api/v1/invoices/${invoice.id}"
        mockMvc.patch(url) {
            ifMatch(mockMvc.currentETag(url))
            contentType = MediaType.APPLICATION_JSON
            content = """{"paidDate":"2026-11-05"}"""
        }
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(billingReading)

        backfill()

        val filled = invoices.get(invoice.id)
        filled.billingKind shouldBe BillingKind.PERIODIC
        filled.paidDate shouldBe LocalDate.parse("2026-11-05")
        filled.fieldSources["paidDate"] shouldBe FieldSource.OWNER
    }

    @Test
    fun `a Hungarian supplier's invoice is never read again`() {
        readInvoice(firstReading.copy(supplierCountry = "HU", supplierEuVatNumber = null, supplierTaxNumber = "11111111-2-42"))

        backfill()

        verify(extractor, times(1)).extract(anyArg(), anyArg(), anyArg())
    }

    @Test
    fun `a reading that fails is tried again by the next run`() {
        val invoice = readInvoice(firstReading)
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenThrow(ExtractionException("overloaded"))

        backfill() shouldBe RunOutcome.FAILED

        doReturn(billingReading).`when`(extractor).extract(anyArg(), anyArg(), anyArg())
        backfill() shouldBe RunOutcome.SUCCEEDED
        invoices.get(invoice.id).billingKind shouldBe BillingKind.PERIODIC
    }

    /** The supply date as the invoice page shows it: what is missing (null once determined). */
    private fun missing(id: InvoiceId): String? =
        JsonPath.read(
            mockMvc
                .get("/api/v1/invoices/$id")
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8),
            "$.supplyDate.missing",
        )

    @Test
    fun `a period billed without its days gets them from one more reading`() {
        val invoice = readInvoice(firstReading.copy(billingKind = "PERIODIC"))
        missing(invoice.id) shouldBe "PERIOD"
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(billingReading)

        backfill()

        val filled = invoices.get(invoice.id)
        filled.billingPeriodStart shouldBe LocalDate.parse("2026-10-01")
        filled.billingPeriodEnd shouldBe LocalDate.parse("2026-10-31")
        missing(invoice.id) shouldBe null
    }

    @Test
    fun `an invoice the earlier billing reading could not complete is read once more by the improved one, then left to the owner`() {
        val invoice = readInvoice(firstReading)
        jdbc
            .sql(
                "insert into invoice_proposal (id, invoice_id, hint, extraction, values, created_at, updated_at) " +
                    "values (:id, :invoice, :hint, '{}', '{}', now(), now())",
            ).param("id", UUID.randomUUID())
            .param("invoice", invoice.id.value)
            .param("hint", PREVIOUS_BILLING_HINT)
            .update()

        backfill()
        backfill()

        verify(extractor, times(2)).extract(anyArg(), anyArg(), anyArg())
        missing(invoice.id) shouldBe "KIND"
    }

    @Test
    fun `a billing reading that takes the document for something other than an invoice still says what it bills`() {
        val invoice = readInvoice(firstReading)
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(billingReading.copy(isInvoice = false, documentKind = "receipt"))

        backfill()

        invoices.get(invoice.id).billingKind shouldBe BillingKind.PERIODIC
    }

    @Test
    fun `invoices whose document Claude cannot read are left to the owner without keeping the backfill running`() {
        val photo =
            mockMvc
                .multipart("/api/v1/documents") {
                    idempotencyKey()
                    file(MockMultipartFile("files", "receipt.heic", "image/heic", "invented photo".toByteArray()))
                }.andReturn()
                .response
                .contentAsString
                .let { JsonPath.read<String>(it, "$[0].documentId") }
        val typedIn =
            (1..BillingBackfill.BATCH + 1).map { n ->
                invoices.importFromSource(
                    TestInvoices
                        .source(
                            direction = InvoiceDirection.INBOUND,
                            number = "EX-$n",
                            issue = "2026-11-02",
                            supplier = Triple("Example Tools Inc", null, "US"),
                            customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                            customerStatus = CustomerVatStatus.DOMESTIC,
                            amounts = TestInvoices.Amounts(bd("12000"), bd(0), rate = null),
                        ).copy(deliveryDate = null),
                    "test",
                )
                InvoiceId(
                    jdbc
                        .sql("select id from invoice where invoice_number = :n")
                        .param("n", "EX-$n")
                        .query(UUID::class.java)
                        .single(),
                )
            }
        jdbc.sql("update invoice set document_id = :doc").param("doc", UUID.fromString(photo)).update()

        backfill()
        shouldNotThrowAny { settle() }

        verify(extractor, times(0)).extract(anyArg(), anyArg(), anyArg())
        typedIn.forEach { missing(it) shouldBe "KIND" }
    }

    private companion object {
        const val JOB = "billing-backfill"

        /** The note the billing reading was asked with before line periods and months were read. */
        const val PREVIOUS_BILLING_HINT =
            "Read what this invoice bills (one supply, a service period or a prepayment), the service period's first and " +
                "last day, and the day it was paid if stated."
    }
}
