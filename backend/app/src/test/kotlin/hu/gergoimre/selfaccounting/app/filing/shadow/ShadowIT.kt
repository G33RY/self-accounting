package hu.gergoimre.selfaccounting.app.filing.shadow

import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.concurrently
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingPaymentService
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparisons
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ReadReturn
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ReturnReader
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.VatRowRead
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.hamcrest.Matchers.hasItem
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.util.UUID

/**
 * The shadow phase with the app taking over from December 2026: the accountant's 2026 returns (VAT
 * June–November, 2658 Q2–Q3) are compared with the app's EXTERNAL shadows.
 */
class ShadowIT : IntegrationTest() {
    @Autowired lateinit var filings: FilingService

    @Autowired lateinit var repo: Filings

    @Autowired lateinit var shadow: ShadowComparisons

    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var payments: FilingPaymentService

    @MockitoBean lateinit var reader: ReturnReader

    @BeforeEach
    fun takeOverInDecember() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
        settings("""{"language":"hu","managedFrom":"2026-12-01"}""").andExpect { status { isOk() } }
    }

    private fun settings(body: String) =
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.also { settle() }

    private fun vat(month: String): Filing = repo.versions(FilingKind.VAT_RETURN, LocalDate.parse(month)).first()

    /** [etag] is the comparison's, as the page that shows it sends. */
    private fun record(
        filing: Filing,
        body: String,
        etag: String? = mockMvc.currentETag("/api/v1/filings/${filing.id}/shadow"),
    ): ResultActionsDsl =
        mockMvc.put("/api/v1/filings/${filing.id}/accountant-figures") {
            etag?.let { ifMatch(it) }
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun zeros(extra: String = "") = """{"figures":{"84.tax":0,"85.tax":0,"86.tax":0$extra}}"""

    private fun openShadowAlerts() = count("alert", "code = 'SHADOW_DIFFERENCE' and acked_at is null")

    @Test
    fun `the dashboard counts the shadow returns while the first return the app files is not yet due`() {
        mockMvc.get("/api/v1/dashboard").andExpect {
            jsonPath("$.shadowPhase.shadowFrom") { value("2026-01-01") }
            jsonPath("$.shadowPhase.managedFrom") { value("2026-12-01") }
            // The app's first return is the 2026 Q4 2658, due on 12 January 2027.
            jsonPath("$.shadowPhase.firstAppDeadline") { value("2027-01-12") }
            jsonPath("$.shadowPhase.returns") { value(8) }
            jsonPath("$.shadowPhase.notRecorded") { value(8) }
            jsonPath("$.shadowPhase.matching") { value(0) }
        }

        record(vat("2026-09-01"), zeros()).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("MATCH") }
        }

        mockMvc.get("/api/v1/dashboard").andExpect {
            jsonPath("$.shadowPhase.matching") { value(1) }
            jsonPath("$.shadowPhase.notRecorded") { value(7) }
        }
        mockMvc.get("/api/v1/filings/shadow").andExpect {
            jsonPath("$.current") { value(true) }
            jsonPath("$.comparisons.length()") { value(8) }
        }
    }

    @Test
    fun `once the first return the app files is overdue the dashboard no longer shows the shadow phase`() {
        // The app's first return is then November's VAT, due on 21 December 2026.
        settings("""{"language":"hu","managedFrom":"2026-11-01"}""").andExpect { status { isOk() } }

        mockMvc.get("/api/v1/dashboard").andExpect { jsonPath("$.shadowPhase") { value(null) } }
        mockMvc.get("/api/v1/filings/shadow").andExpect {
            jsonPath("$.current") { value(false) }
            jsonPath("$.comparisons.length()") { value(7) }
        }
    }

    @Test
    fun `a row that differs raises one warning listing it, never an approval, and closes once corrected`() {
        val october = vat("2026-10-01")
        val approvalRequests = count("notification", "dedupe_key like 'filing-approval:%'")

        record(october, """{"figures":{"84.tax":5,"85.tax":0,"86.tax":0},"submissionRef":"KAT-10"}""").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("DIFFERENCE") }
            jsonPath("$.differences.length()") { value(1) }
            jsonPath("$.differences[0].key") { value("84.tax") }
            jsonPath("$.differences[0].app") { value(0) }
            jsonPath("$.differences[0].accountant") { value(5) }
            jsonPath("$.accountant.verification") { value("OWNER_ENTERED") }
            jsonPath("$.accountant.submissionRef") { value("KAT-10") }
        }

        openShadowAlerts() shouldBe 1
        jdbc.sql("select severity from alert where code = 'SHADOW_DIFFERENCE'").query(String::class.java).single() shouldBe "WARNING"
        jdbc.sql("select details::text from alert where code = 'SHADOW_DIFFERENCE'").query(String::class.java).single() shouldContain
            "Row 84, tax: app 0\u00A0HUF thousand, accountant 5\u00A0HUF thousand"
        // The signals also run in the setup (the reserve follows each new return) and send their own messages.
        count("notification", "dedupe_key in (select 'alert:' || id from alert where code = 'SHADOW_DIFFERENCE')") shouldBe 1
        vat("2026-10-01").state shouldBe FilingState.EXTERNAL
        count("notification", "dedupe_key like 'filing-approval:%'") shouldBe approvalRequests
        // The daily check finds the same difference: no second alert.
        shadow.check() shouldBe 0

        record(october, zeros()).andExpect { jsonPath("$.status") { value("MATCH") } }

        openShadowAlerts() shouldBe 0
        mockMvc.get("/api/v1/filings/${october.id}/accountant-figures").andExpect {
            jsonPath("$.figures['84.tax']") { value(0) }
            jsonPath("$.submissionRef") { value("KAT-10") }
        }
    }

    @Test
    fun `figures are checked against the return's own rows`() {
        val october = vat("2026-10-01")
        record(october, zeros(""","99.tax":1""")).andExpect { status { isBadRequest() } }
        record(october, """{"figures":{"84.tax":0}}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.shadow.missingFigures") }
            jsonPath("$.params.missing") { value("85.tax, 86.tax") }
        }
        record(october, """{"figures":{"84.tax":1.5,"85.tax":0,"86.tax":0}}""").andExpect { status { isBadRequest() } }
        record(october, """{"figures":{"84.tax":-1,"85.tax":0,"86.tax":0}}""").andExpect { status { isBadRequest() } }
        val q3 = repo.versions(FilingKind.CONTRIBUTIONS_2658, LocalDate.parse("2026-07-01")).first()
        record(q3, """{"figures":{"TB":0}}""").andExpect { status { isBadRequest() } }
        record(q3, """{"figures":{"TB":0,"SZOCHO":0}}""").andExpect {
            status { isOk() }
            jsonPath("$.unit") { value("HUF") }
        }
        count("filing_accountant_figures") shouldBe 1

        // A period the app files has nothing to compare.
        settings("""{"language":"hu","managedFrom":"2026-11-01","openingVatCarryForward":0}""").andExpect { status { isOk() } }
        // November has no comparison to take an ETag from; nothing is recorded for it, so its figures are at version 0.
        record(vat("2026-11-01"), zeros(), ETagSupport.toETag(0)).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("error.shadow.notExternal") }
        }
    }

    @Test
    fun `the accountant's row 86 is the next shadow's row 82, and their last one before the take-over is the opening carry`() {
        record(vat("2026-09-01"), zeros().replace("\"86.tax\":0", "\"86.tax\":7")).andExpect { status { isOk() } }

        mockMvc.get("/api/v1/filings/${vat("2026-10-01").id}/shadow").andExpect {
            jsonPath("$.appFigures['82.tax']") { value(7) }
            jsonPath("$.appFigures['86.tax']") { value(7) }
        }

        // November's shadow carries October's 7 too: 82 = 7, 83 = −7, 86 = 7.
        record(
            vat("2026-11-01"),
            """{"figures":{"82.tax":7,"83.tax":-7,"84.tax":0,"85.tax":0,"86.tax":3}}""",
        ).andExpect { status { isOk() } }
        mockMvc.get("/api/v1/settings").andExpect { jsonPath("$.openingVatCarryForward") { value(3) } }
    }

    @Test
    fun `the accountant's return is a document of its return, not an incoming file`() {
        val october = vat("2026-10-01")
        mockMvc
            .multipart("/api/v1/filings/${october.id}/accountant-figures/document") {
                idempotencyKey()
                file(MockMultipartFile("file", "konyvelo-oktober.pdf", "application/pdf", TestMails.PDF + "october".toByteArray()))
            }.andExpect { status { isOk() } }
        val document =
            jdbc
                .sql("select document_id from filing_accountant_figures")
                .query(UUID::class.java)
                .single()
                .toString()

        mockMvc.get("/api/v1/documents/$document").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("FILING") }
            jsonPath("$.filingId") { value(october.id.toString()) }
            jsonPath("$.filingRole") { value("ACCOUNTANT_RETURN") }
        }
        mockMvc.get("/api/v1/documents").andExpect {
            status { isOk() }
            jsonPath("$.items[*].id") { value(not(hasItem(document))) }
        }
    }

    @Test
    fun `a return read by Claude is recorded unverified, another period's return records nothing, and the owner confirms it`() {
        `when`(reader.enabled).thenReturn(true)

        fun reads(
            vararg rows: VatRowRead,
            start: String = "2026-10-01",
            end: String = "2026-10-31",
        ) = `when`(reader.read(anyArg(), anyArg(), anyArg())).thenReturn(
            ReadReturn(
                isTaxReturn = true,
                documentKind = "bevallás",
                formCode = "2665",
                periodStart = start,
                periodEnd = end,
                submissionRef = "KAT-77",
                vatRows = rows.toList(),
            ),
        )
        val october = vat("2026-10-01")

        fun attach(name: String) =
            mockMvc.multipart("/api/v1/filings/${october.id}/accountant-figures/document") {
                idempotencyKey()

                file(MockMultipartFile("file", name, "application/pdf", TestMails.PDF + name.toByteArray()))
            }

        reads(VatRowRead("84", null, "0"))
        attach("first.pdf").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("MATCH") }
            jsonPath("$.accountant.verification") { value("AI_UNVERIFIED") }
            jsonPath("$.accountant.submissionRef") { value("KAT-77") }
            // An empty row on the '65 is zero.
            jsonPath("$.accountant.figures['86.tax']") { value(0) }
            jsonPath("$.accountant.reading.applied") { value(true) }
        }
        count("document", "status = 'FILING' and storage_key like 'accountant-returns/%'") shouldBe 1

        reads(VatRowRead("84", null, "9"))
        attach("second.pdf").andExpect { jsonPath("$.status") { value("DIFFERENCE") } }
        jdbc.sql("select message_key from alert where code = 'SHADOW_DIFFERENCE'").query(String::class.java).single() shouldBe
            "alert.SHADOW_DIFFERENCE.aiRead"

        reads(VatRowRead("84", null, "1"), start = "2026-09-01", end = "2026-09-30")
        attach("september.pdf").andExpect {
            jsonPath("$.accountant.reading.applied") { value(false) }
            jsonPath("$.accountant.reading.problems[0].key") { value("shadow.reading.wrongPeriod") }
            jsonPath("$.accountant.figures['84.tax']") { value(9) }
        }

        record(october, zeros()).andExpect {
            jsonPath("$.status") { value("MATCH") }
            jsonPath("$.accountant.verification") { value("OWNER_ENTERED") }
            jsonPath("$.accountant.documentId") { exists() }
        }
        openShadowAlerts() shouldBe 0
    }

    @Test
    fun `without anything recorded, the tax the bank shows paid for the period is compared with the shadow's payable`() {
        invoices.importFromSource(TestInvoices.sale("E-2026-10", "2026-10-03", 120_000, 32_400), "test")
        val id = jdbc.sql("select id from invoice where invoice_number = 'E-2026-10'").query(UUID::class.java).single()
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"vatRate":0.27,"netAmount":120000,"vatAmount":32400,""" +
                    """"grossAmount":152400,"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        filings.refreshAll()
        uploadDebit("30000.00", "2026-11-18")

        mockMvc.get("/api/v1/filings/${vat("2026-10-01").id}/shadow").andExpect {
            jsonPath("$.status") { value("DIFFERENCE") }
            jsonPath("$.payments[0].taxType") { value("VAT") }
            jsonPath("$.payments[0].shadowPayable.amount") { value("32000") }
            jsonPath("$.payments[0].shadowPayable.currency") { value("HUF") }
            jsonPath("$.payments[0].paid.amount") { value("30000.00") }
            jsonPath("$.payments[0].paidOn") { value("2026-11-18") }
            jsonPath("$.payments[0].status") { value("DIFFERENCE") }
        }
        shadow.check() shouldBe 1
        jdbc.sql("select details::text from alert where code = 'SHADOW_DIFFERENCE'").query(String::class.java).single() shouldContain
            "30000"
        // The app's own payment matching leaves the accountant's periods alone.
        payments.matchPayments()
        count("filing_payment_match") shouldBe 0
    }

    @Test
    fun `a payment of the shadow's amount agrees, and the return stays not recorded until the accountant's figures are in`() {
        invoices.importFromSource(TestInvoices.sale("E-2026-10", "2026-10-03", 120_000, 32_400), "test")
        val id = jdbc.sql("select id from invoice where invoice_number = 'E-2026-10'").query(UUID::class.java).single()
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"vatRate":0.27,"netAmount":120000,"vatAmount":32400,""" +
                    """"grossAmount":152400,"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        filings.refreshAll()
        uploadDebit("32000.00", "2026-11-19")

        mockMvc.get("/api/v1/filings/${vat("2026-10-01").id}/shadow").andExpect {
            jsonPath("$.status") { value("NOT_RECORDED") }
            jsonPath("$.payments[0].status") { value("MATCH") }
        }
        // September had nothing to pay: no payment line, so no signal.
        mockMvc.get("/api/v1/filings/${vat("2026-09-01").id}/shadow").andExpect { jsonPath("$.payments.length()") { value(0) } }
    }

    private fun uploadDebit(
        amount: String,
        date: String,
    ) {
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()

                file(
                    MockMultipartFile(
                        "file",
                        "nov.csv",
                        "text/csv",
                        """
                        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
                        TRANSFER,Current,$date 09:00:00,$date 09:00:05,To NAV 10032000-01076868 8123456789,-$amount,0.00,HUF,COMPLETED,100000.00
                        """.trimIndent().toByteArray(),
                    ),
                )
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
    }

    /** Mockito's matchers return null; a generic return type keeps Kotlin from null-checking it at the call site. */
    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    @Test
    fun `the comparison carries the figures' ETag, which each recording moves on`() {
        val october = vat("2026-10-01")
        mockMvc.get("/api/v1/filings/${october.id}/shadow").andExpect {
            header { string(HttpHeaders.ETAG, ETagSupport.toETag(0)) }
            jsonPath("$.accountantFiguresVersion") { value(0) }
        }

        record(october, zeros(), ETagSupport.toETag(0)).andExpect {
            status { isOk() }
            header { string(HttpHeaders.ETAG, ETagSupport.toETag(1)) }
            jsonPath("$.accountantFiguresVersion") { value(1) }
            jsonPath("$.accountant.version") { value(1) }
        }
        mockMvc.get("/api/v1/filings/${october.id}/accountant-figures").andExpect {
            header { string(HttpHeaders.ETAG, ETagSupport.toETag(1)) }
            jsonPath("$.version") { value(1) }
        }
        mockMvc.get("/api/v1/filings/shadow").andExpect {
            // In period order: 2658 Q2, VAT June, VAT July, 2658 Q3, VAT August–November; only October's VAT is recorded.
            jsonPath("$.comparisons[6].filingId") { value(october.id.toString()) }
            jsonPath("$.comparisons[6].accountantFiguresVersion") { value(1) }
            jsonPath("$.comparisons[7].accountantFiguresVersion") { value(0) }
        }
    }

    @Test
    fun `figures written from a stale or no ETag are refused and change nothing`() {
        val october = vat("2026-10-01")
        record(october, zeros(), ETagSupport.toETag(0)).andExpect { status { isOk() } }

        // A page that still showed "nothing recorded" cannot overwrite the accountant's figures.
        record(october, """{"figures":{"84.tax":5,"85.tax":0,"86.tax":0}}""", ETagSupport.toETag(0)).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }
        record(october, """{"figures":{"84.tax":5,"85.tax":0,"86.tax":0}}""", etag = null).andExpect {
            status { isEqualTo(428) }
            jsonPath("$.code") { value("web.etag.if_match_required") }
        }

        mockMvc.get("/api/v1/filings/${october.id}/accountant-figures").andExpect {
            jsonPath("$.figures['84.tax']") { value(0) }
            jsonPath("$.version") { value(1) }
        }
        count("audit_log", "action = 'SHADOW_FIGURES_RECORDED'") shouldBe 1
    }

    @Test
    fun `two first recordings of the accountant's figures, one is stored and the other is a conflict`() {
        val october = vat("2026-10-01")
        val nothingRecorded = ETagSupport.toETag(0)

        val responses =
            concurrently(
                { record(october, zeros(), nothingRecorded).andReturn().response },
                { record(october, """{"figures":{"84.tax":5,"85.tax":0,"86.tax":0}}""", nothingRecorded).andReturn().response },
            )

        responses.map { it.status } shouldContainExactly listOf(200, 409)
        responses.last().contentAsString.contains("web.etag.version_mismatch") shouldBe true
        count("audit_log", "action = 'SHADOW_FIGURES_RECORDED'") shouldBe 1
        mockMvc.get("/api/v1/filings/${october.id}/accountant-figures").andExpect { jsonPath("$.version") { value(1) } }
    }
}
