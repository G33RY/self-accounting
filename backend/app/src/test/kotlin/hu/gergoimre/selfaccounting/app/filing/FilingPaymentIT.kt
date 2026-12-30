package hu.gergoimre.selfaccounting.app.filing

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.IntegrationTest.Companion.TEST_OWNER
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingPaymentService
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.writeWhileAnotherCommits
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.util.UUID

/** A tax debit in the bank marks the filing it pays as paid; a different amount is an alert. */
class FilingPaymentIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var filings: FilingService

    @Autowired
    lateinit var repo: Filings

    @Autowired
    lateinit var payments: FilingPaymentService

    @Autowired
    lateinit var tx: TransactionTemplate

    /** The precondition a page sends when it shows the return at [rowVersion]. */
    private fun seenAt(rowVersion: Int) =
        IfMatch(MockHttpServletRequest().apply { addHeader(HttpHeaders.IF_MATCH, ETagSupport.toETag(rowVersion)) })

    private val november = LocalDate.parse("2026-11-01")

    @BeforeEach
    fun novemberVatPayable() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
        invoices.importFromSource(TestInvoices.sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        val id = jdbc.sql("select id from invoice where invoice_number = 'E-2026-11'").query(UUID::class.java).single()
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"vatRate":0.27,"netAmount":120000,"vatAmount":32400,""" +
                    """"grossAmount":152400,"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        filings.refreshAll()
        mockMvc
            .post("/api/v1/filings/${vat().id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${vat().id}"))
            }.andExpect { status { isOk() } }
    }

    private fun vat(): Filing = repo.versions(FilingKind.VAT_RETURN, november).first()

    private fun uploadDebit(
        amount: String,
        date: String = "2026-12-15",
    ) {
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()

                file(
                    MockMultipartFile(
                        "file",
                        "dec.csv",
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

    @Test
    fun `the exact VAT debit marks the filing paid and records the bank transaction`() {
        // The return's payable is in thousand forints: 32 400 → 32 000.
        uploadDebit("32000.00")
        val debit = jdbc.sql("select id from bank_transaction").query(UUID::class.java).single()
        jdbc.sql("select category || '/' || tax_type from bank_transaction").query(String::class.java).single() shouldBe "TAX_PAYMENT/VAT"
        val etagBefore = mockMvc.currentETag("/api/v1/filings/${vat().id}")

        awaitRun(mockMvc.post("/api/v1/filings/match-payments") { idempotencyKey() }.andExpect { status { isAccepted() } }) shouldBe
            RunOutcome.SUCCEEDED
        count("job_run", "job = 'tax-payment-matching' and summary like '%Tax payments matched: 1, returns marked paid: 1,%'") shouldBe 1

        val filing = vat()
        filing.paidAt.shouldNotBeNull()
        // The job's write moved the ETag on, so a page showing the unpaid filing can no longer write over it.
        mockMvc.currentETag("/api/v1/filings/${filing.id}") shouldNotBe etagBefore
        filing.paidHuf!!.amount.compareTo(bd(32_000)) shouldBe 0
        mockMvc.get("/api/v1/filings/${filing.id}/payment-matches").andExpect {
            jsonPath("$[0].bankTransactionId") { value(debit.toString()) }
            jsonPath("$[0].taxType") { value("VAT") }
        }
        count("audit_log", "action = 'FILING_PAID' and details->>'via' = 'BANK_MATCH'") shouldBe 1
        count("alert", "code like 'NAV_PAYMENT%'") shouldBe 0

        // Running again neither matches the debit twice nor raises anything.
        payments.matchPayments().matched shouldBe 0
        count("filing_payment_match") shouldBe 1
    }

    /**
     * The matching reads the unpaid returns before it marks one paid. A payment the owner marks by hand
     * in between stands: the bank's match is recorded, but the owner's amount and day are not replaced,
     * and the return is recorded paid once.
     */
    @Test
    fun `a payment the owner marks by hand while the bank matching runs is kept, and the return is recorded paid once`() {
        uploadDebit("32000.00")
        val filing = vat()
        val ownersPayment = Money(bd(32_400), Forint.HUF)

        writeWhileAnotherCommits(tx, jdbc, "filing", other = {
            filings.markPaid(filing.id, ownersPayment, TEST_OWNER, seenAt(filing.rowVersion))
        }) { payments.matchPayments() }

        vat().paidHuf!!.amount.compareTo(bd(32_400)) shouldBe 0
        count("filing_payment_match") shouldBe 1
        count("audit_log", "action = 'FILING_PAID'") shouldBe 1
    }

    @Test
    fun `an underpayment is matched and raises a warning with the difference`() {
        uploadDebit("22000.00")

        payments.matchPayments()

        jdbc
            .sql(
                "select difference from filing_payment_match",
            ).query(java.math.BigDecimal::class.java)
            .single()
            .compareTo(bd(-10_000)) shouldBe
            0
        val alert =
            jdbc
                .sql(
                    "select severity || '|' || message from alert where code = 'NAV_PAYMENT_AMOUNT_DIFFERS'",
                ).query(String::class.java)
                .single()
        alert.substringBefore('|') shouldBe "WARNING"
        alert.contains("underpaid by HUF\u00A010,000") shouldBe true
        count(
            "notification",
            "dedupe_key in (select 'alert:' || id from alert where code = 'NAV_PAYMENT_AMOUNT_DIFFERS')",
        ) shouldBe 1
    }

    @Test
    fun `a payment alert names the return by its name and period in the reader's language, never by its code`() {
        uploadDebit("22000.00")
        payments.matchPayments()

        fun alertText(language: String): String =
            JsonPath
                .read<List<String>>(
                    mockMvc
                        .get("/api/v1/alerts") { header("Accept-Language", language) }
                        .andReturn()
                        .response
                        .getContentAsString(Charsets.UTF_8),
                    "$.items[?(@.code == 'NAV_PAYMENT_AMOUNT_DIFFERS')].text.message",
                ).single()

        alertText("en") shouldContain "VAT return (form "
        alertText("hu") shouldContain "ÁFA-bevallás (nyomtatvány: "
        alertText("en") shouldNotContain "VAT_RETURN"
        alertText("hu") shouldNotContain "VAT_RETURN"
        alertText("hu") shouldNotContain "VAT return"
    }

    @Test
    fun `a tax debit that fits no filing stays unmatched and is an alert, and manual marking still works`() {
        uploadDebit("1234.00", date = "2026-12-20")
        jdbc.sql("update filing set payments = '[]'::jsonb where id = :id").param("id", vat().id.value).update()

        payments.matchPayments()

        count("filing_payment_match") shouldBe 0
        vat().paidAt.shouldBeNull()
        count("alert", "code = 'NAV_PAYMENT_UNEXPLAINED'") shouldBe 1
        mockMvc
            .post("/api/v1/filings/${vat().id}/mark-paid") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${vat().id}"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amountHuf":{"amount":"32000","currency":"HUF"}}"""
            }.andExpect { status { isOk() } }
        vat().paidAt.shouldNotBeNull()
    }

    @Test
    fun `a paid amount in another currency than forints is refused and names the field`() {
        mockMvc
            .post("/api/v1/filings/${vat().id}/mark-paid") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${vat().id}"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amountHuf":{"amount":"100","currency":"EUR"}}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("error.amount.notHuf") }
                jsonPath("$.params.field") { value("amountHuf") }
                jsonPath("$.params.currency") { value("EUR") }
            }
        vat().paidAt.shouldBeNull()
    }

    @Test
    fun `a paid amount sent as a JSON number instead of exact text is a malformed request`() {
        mockMvc
            .post("/api/v1/filings/${vat().id}/mark-paid") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${vat().id}"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amountHuf":{"amount":32000,"currency":"HUF"}}"""
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("request.malformed") }
            }
        vat().paidAt.shouldBeNull()
    }
}
