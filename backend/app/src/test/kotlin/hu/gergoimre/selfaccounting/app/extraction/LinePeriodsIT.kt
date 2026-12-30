package hu.gergoimre.selfaccounting.app.extraction

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.extraction.internal.BillingBackfill
import hu.gergoimre.selfaccounting.app.extraction.internal.ExtractionService
import hu.gergoimre.selfaccounting.app.extraction.internal.ReExtractionService
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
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
import java.util.UUID

/**
 * Period-billed purchases whose lines bill different periods (an invented plan upgrade: the new plan
 * for a month, a credit for the old plan's unused days). Each line's period is read as printed; the
 * invoice as a whole decides its supply date, never a line.
 */
class LinePeriodsIT : IntegrationTest() {
    @MockitoBean
    lateinit var extractor: InvoiceExtractor

    @Autowired
    lateinit var extraction: ExtractionService

    @BeforeEach
    fun enable() {
        `when`(extractor.enabled).thenReturn(true)
    }

    /** Mockito's matchers return null; a generic return type keeps Kotlin from null-checking it at the call site. */
    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    /** Claude's tool answer as JSON, as the extractor receives it. */
    private fun reading(toolInput: String): ExtractedInvoice = json.read(toolInput, ExtractedInvoice::class.java)

    /** The invoice [reading] makes of an uploaded document. */
    private fun readInvoice(reading: ExtractedInvoice): InvoiceId {
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading)
        mockMvc.multipart("/api/v1/documents") {
            idempotencyKey()
            file(MockMultipartFile("files", "upgrade.pdf", "application/pdf", TestMails.PDF))
        }
        extraction.processPending()
        return InvoiceId(jdbc.sql("select id from invoice").query(UUID::class.java).single())
    }

    private fun page(
        id: InvoiceId,
        language: String = "en",
    ): String =
        mockMvc
            .get("/api/v1/invoices/$id") { header("Accept-Language", language) }
            .andReturn()
            .response
            .getContentAsString(Charsets.UTF_8)

    @Test
    fun `each line's period is kept as printed, and a line printing none has none`() {
        val id =
            readInvoice(
                reading(
                    upgrade(
                        """
                        {"description": "Example Pro plan", "amount": "30.00", "periodStart": "2026-11-20", "periodEnd": "2026-12-20"},
                        {"description": "Setup fee", "amount": "5.00", "periodStart": null, "periodEnd": null}
                        """,
                    ),
                ),
            )

        val lines = JsonPath.read<List<Map<String, Any?>>>(page(id), "$.linePeriods")

        lines shouldBe
            listOf(
                mapOf("description" to "Example Pro plan", "amount" to "30.00", "periodStart" to "2026-11-20", "periodEnd" to "2026-12-20"),
                mapOf("description" to "Setup fee", "amount" to "5.00", "periodStart" to null, "periodEnd" to null),
            )
    }

    private fun supply(
        id: InvoiceId,
        language: String = "en",
    ): Map<String, Any?> = JsonPath.read(page(id, language), "$.supplyDate")

    private fun checkCodes(id: InvoiceId): List<String> = JsonPath.read(page(id), "$.checks[*].code")

    @Test
    fun `lines billing different periods give the whole invoice its issue date, and the page says it is the owner's decision`() {
        val id = readInvoice(reading(upgrade("$PRO,$EXTRA_USAGE", issueDate = "2026-11-22", dueDate = "2026-12-05")))

        val en = supply(id)
        en["date"] shouldBe "2026-11-22"
        en["rule"] shouldBe "LINE_PERIODS_ISSUE_DATE"
        en["blocking"] shouldBe false
        en["missing"] shouldBe null
        en["message"] shouldBe
            "2026-11-22: its lines bill different periods, so the whole invoice takes its issue date (owner's decision)"
        supply(id, "hu")["message"] shouldBe
            "2026-11-22: a számla sorai különböző időszakokat számláznak, ezért az egész számla a kiállítás napját kapja " +
            "(a tulajdonos döntése)"
        checkCodes(id).contains("SUPPLY_DATE_UNKNOWN") shouldBe false
    }

    @Test
    fun `a supply date the invoice prints decides for lines billing different periods`() {
        val id = readInvoice(reading(upgrade("$PRO,$UNUSED_BASIC", deliveryDate = "2026-11-24")))

        val en = supply(id)
        en["date"] shouldBe "2026-11-24"
        en["rule"] shouldBe "LINE_PERIODS_PRINTED"
        en["message"] shouldBe
            "2026-11-24: its lines bill different periods, so the whole invoice takes the supply date printed on it " +
            "(owner's decision)"
    }

    @Test
    fun `a line without a readable period beside one with a period still gives the invoice its issue date`() {
        val unreadable = """{"description": "Setup fee", "amount": "5.00", "periodStart": "late 2026", "periodEnd": null}"""
        val id = readInvoice(reading(upgrade("$PRO,$unreadable")))

        supply(id)["rule"] shouldBe "LINE_PERIODS_ISSUE_DATE"
    }

    @Test
    fun `lines that all bill one period keep the 58 § period rule on it`() {
        val id = readInvoice(reading(upgrade("$PRO,$PRO", dueDate = "2026-12-05")))

        val en = supply(id)
        en["rule"] shouldBe "PERIOD_ISSUE_DATE"
        en["date"] shouldBe "2026-11-20"
    }

    /** The fields the page's problems point at for the unknown supply date. */
    private fun supplyCheckFields(id: InvoiceId): List<String> =
        JsonPath.read(page(id), "$.checks[?(@.code == 'SUPPLY_DATE_UNKNOWN')].field")

    @Test
    fun `a question about a period nobody read marks both of its days`() {
        val id = readInvoice(reading(upgrade("")))

        supplyCheckFields(id) shouldBe listOf("billingPeriodStart", "billingPeriodEnd")
    }

    @Test
    fun `a question about lines without any period marks both days of the invoice's period`() {
        val id = readInvoice(reading(upgrade("""{"description": "Setup fee", "amount": "5.00"}""")))

        supplyCheckFields(id) shouldBe listOf("billingPeriodStart", "billingPeriodEnd")
    }

    @Test
    fun `a period the owner set for the whole invoice decides, whatever its lines bill`() {
        val id = readInvoice(reading(upgrade(PRO + "," + UNUSED_BASIC)))
        val url = "/api/v1/invoices/$id"
        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{"billingPeriodStart":"2026-11-01","billingPeriodEnd":"2026-11-15"}"""
            }.andExpect { status { isOk() } }

        val en = supply(id)
        en["rule"] shouldBe "PERIOD_DUE_DATE"
        en["date"] shouldBe "2026-11-20"
    }

    /**
     * An invoice as the reading before line periods left it: periodic, lines billing different periods
     * said only in notes, so its period is missing; the billing backfill already read it once with its
     * current note, which found nothing more.
     */
    private fun waitingFromEarlierReading(dueDate: String = "2026-11-20"): InvoiceId {
        val earlier =
            reading(upgrade("", dueDate = dueDate)).copy(notes = "The lines bill different periods (20 Nov – 20 Dec and 20 Nov – 4 Dec).")
        val id = readInvoice(earlier)
        jdbc
            .sql(
                "insert into invoice_proposal (id, invoice_id, hint, extraction, values, created_at, updated_at) " +
                    "values (:id, :invoice, :hint, '{}', '{}', now(), now())",
            ).param("id", UUID.randomUUID())
            .param("invoice", id.value)
            .param("hint", ReExtractionService.BILLING_HINT)
            .update()
        supply(id)["missing"] shouldBe "PERIOD"
        return id
    }

    private fun backfill(): RunOutcome =
        awaitRun(
            mockMvc.post("/api/v1/jobs/${BillingBackfill.JOB}/run") {
                idempotencyKey()
            },
        )

    @Test
    fun `an invoice already waiting for its period is read once more for its lines' periods, then takes its issue date`() {
        val id = waitingFromEarlierReading()
        `when`(extractor.extract(anyArg(), anyArg(), anyArg())).thenReturn(reading(upgrade("$PRO,$UNUSED_BASIC")))

        backfill() shouldBe RunOutcome.SUCCEEDED
        backfill()

        verify(extractor, times(2)).extract(anyArg(), anyArg(), anyArg())
        val en = supply(id)
        en["date"] shouldBe "2026-11-20"
        en["rule"] shouldBe "LINE_PERIODS_ISSUE_DATE"
        JsonPath.read<String>(page(id), "$.provenance.linePeriods.source") shouldBe "CLAUDE"
    }

    @Test
    fun `an invoice read again whose lines print no period keeps waiting, and is not read a third time`() {
        val id = waitingFromEarlierReading()
        `when`(extractor.extract(anyArg(), anyArg(), anyArg()))
            .thenReturn(reading(upgrade("""{"description": "Setup fee", "amount": "5.00"}""")))

        backfill()
        backfill()

        verify(extractor, times(2)).extract(anyArg(), anyArg(), anyArg())
        supply(id)["missing"] shouldBe "PERIOD"
    }

    @Test
    fun `an invoice the owner confirmed is never read again for its lines' periods`() {
        val id = waitingFromEarlierReading()
        val url = "/api/v1/invoices/$id"
        mockMvc
            .post("$url/confirm") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{"override":false}"""
            }.andExpect { status { isOk() } }

        backfill()

        verify(extractor, times(1)).extract(anyArg(), anyArg(), anyArg())
    }

    @Test
    fun `an invoice the owner edited is never read again for its lines' periods`() {
        val id = waitingFromEarlierReading()
        val url = "/api/v1/invoices/$id"
        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{"paidDate":"2026-11-21"}"""
            }.andExpect { status { isOk() } }

        backfill()

        verify(extractor, times(1)).extract(anyArg(), anyArg(), anyArg())
        supply(id)["missing"] shouldBe "PERIOD"
    }

    private companion object {
        /** One linePeriods entry of the tool's answer. */
        fun line(
            description: String,
            amount: String,
            start: String,
            end: String,
        ) = """{"description": "$description", "amount": "$amount", "periodStart": "$start", "periodEnd": "$end"}"""

        val PRO = line("Example Pro plan", "30.00", "2026-11-20", "2026-12-20")
        val UNUSED_BASIC = line("Unused time on Example Basic plan", "-6.00", "2026-11-20", "2026-12-04")
        val EXTRA_USAGE = line("Extra usage", "4.00", "2026-11-01", "2026-11-15")

        /**
         * An invented Irish supplier's upgrade invoice, issued and due on 20 November 2026, whose lines
         * bill [lines] (the tool's linePeriods entries); no period in its header.
         */
        fun upgrade(
            lines: String,
            issueDate: String = "2026-11-20",
            dueDate: String = "2026-11-20",
            deliveryDate: String? = null,
        ): String =
            """
            {
              "isInvoice": true,
              "documentKind": "invoice",
              "supplierName": "Example Plans Ltd",
              "supplierCountry": "IE",
              "supplierEuVatNumber": "IE7654321X",
              "customerName": "Saját EV",
              "customerTaxNumbers": ["HU12345676"],
              "invoiceNumber": "EP-1120",
              "issueDate": "$issueDate",
              "paymentDueDate": "$dueDate",
              "deliveryDate": ${deliveryDate?.let { "\"$it\"" }},
              "currency": "EUR",
              "vatLines": [{"ratePercent": null, "net": "24.00", "vat": "0", "gross": "24.00"}],
              "totalNet": "24.00",
              "totalVat": "0",
              "totalGross": "24.00",
              "vatCharged": false,
              "goodsOrServices": "SERVICES",
              "billingKind": "PERIODIC",
              "linePeriods": [$lines]
            }
            """.trimIndent()
    }
}
