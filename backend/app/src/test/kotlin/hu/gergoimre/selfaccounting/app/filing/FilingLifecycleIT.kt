package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.bank.bankTransactionETag
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.ComputedFiling
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.Payment
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

class FilingLifecycleIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var filings: FilingService

    @Autowired
    lateinit var repo: Filings

    private val november = LocalDate.parse("2026-11-01")

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun current(
        kind: FilingKind,
        start: LocalDate,
    ): Filing = repo.versions(kind, start).first()

    private fun sale(
        number: String,
        delivery: String,
        net: Long,
        vat: Long,
    ) = TestInvoices.sale(number, delivery, net, vat)

    private fun invoiceId(number: String) =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()

    /** [reason] is required once the amounts differ from what NAV reported. */
    private fun patchLines(
        id: UUID,
        net: Long,
        vat: Long,
        reason: String? = null,
    ) = mockMvc.patch("/api/v1/invoices/$id") {
        ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
        contentType = MediaType.APPLICATION_JSON
        val reasonJson = reason?.let { ""","reason":"$it"""" } ?: ""
        content =
            """{"lines":[{"vatRate":0.27,"netAmount":$net,"vatAmount":$vat,""" +
            """"grossAmount":${net + vat},"vatTreatment":"DOMESTIC_SALE"}]$reasonJson}"""
    }

    private fun classifyAsDomesticSale(
        id: UUID,
        net: Long,
        vat: Long,
        reason: String? = null,
    ) = patchLines(id, net, vat, reason).andExpect {
        status { isOk() }
        jsonPath("$.classificationStatus") { value("CONFIRMED") }
    }

    @Test
    fun `saving the profile builds a nil return awaiting approval for every finished month since the start`() {
        val vat = filings.list(FilingKind.VAT_RETURN, includeSuperseded = false)

        vat.map { it.periodStart.toString() } shouldContainExactly
            listOf("2026-11-01", "2026-10-01", "2026-09-01", "2026-08-01", "2026-07-01", "2026-06-01")
        vat.all { it.state == FilingState.AWAITING_APPROVAL && it.payableHuf!!.isZero } shouldBe true
        // 2026-08-20 is a holiday and 08-21 a swapped rest day, so the July deadline moves to Monday 08-24.
        current(FilingKind.VAT_RETURN, LocalDate.parse("2026-07-01")).deadline shouldBe LocalDate.parse("2026-08-24")
    }

    @Test
    fun `a domestic sale classified by the owner makes November payable with the NAV account and közlemény`() {
        invoices.importFromSource(sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        // Saving recomputes at once: November gets a new version awaiting approval, and the answer says so.
        classifyAsDomesticSale(invoiceId("E-2026-11"), 120_000, 32_400).andExpect {
            jsonPath("$.filingImpact[0].outcome") { value("RECOMPUTED") }
            jsonPath("$.filingImpact[0].label") { value("VAT return (form 2665) 2026-11-01 – 2026-11-30") }
        }

        // The button starts the filings-refresh job (202), which finds nothing more to change.
        awaitRun(mockMvc.post("/api/v1/filings/refresh") { idempotencyKey() }.andExpect { status { isAccepted() } }) shouldBe
            RunOutcome.SUCCEEDED
        count("job_run", "job = 'filings-refresh' and summary like '%new versions: 0,%'") shouldBe 1

        val filing = current(FilingKind.VAT_RETURN, november)
        filing.version shouldBe 2
        filing.state shouldBe FilingState.AWAITING_APPROVAL
        filing.payableHuf!!.amount.compareTo(bd(32_000)) shouldBe 0
        filing.payments shouldContainExactly
            listOf(
                Payment(
                    hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
                        .text("payment.label.VAT"),
                    "10032000-01076868",
                    filing.payableHuf.amount,
                    "8123456789",
                    TaxType.VAT,
                ),
            )
        repo.versions(FilingKind.VAT_RETURN, november).last().state shouldBe FilingState.SUPERSEDED
    }

    @Test
    fun `a sale core cannot classify blocks its period until the owner decides once for the customer`() {
        invoices.importFromSource(
            TestInvoices.sale(
                "E-2026-11",
                "2026-11-03",
                120_000,
                32_400,
                customerCountry = null,
                customerTaxNumber = null,
                customerStatus = null,
            ),
            "test",
        )

        filings.refreshAll()

        val blocked = current(FilingKind.VAT_RETURN, november)
        blocked.state shouldBe FilingState.BLOCKED
        blocked.issues.map(Issue::code) shouldContain "INVOICE_UNCLASSIFIED"
        count("alert", "code = 'FILING_BLOCKED' and subject_id = '${blocked.id}'") shouldBe 1
        mockMvc
            .post("/api/v1/filings/${blocked.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${blocked.id}"))
            }.andExpect { status { isConflict() } }

        val question =
            jdbc
                .sql(
                    "select id from question where kind = 'SUPPLIER_VAT_TREATMENT' and status = 'OPEN'",
                ).query(UUID::class.java)
                .single()
        mockMvc
            .post("/api/v1/questions/$question/answer") {
                idempotencyKey()

                contentType = MediaType.APPLICATION_JSON
                content = """{"answer":"DOMESTIC_SALE"}"""
            }.andExpect { status { isOk() } }
        settle()
        count("partner_decision", "field = 'VAT_TREATMENT_OUTBOUND' and value = 'DOMESTIC_SALE'") shouldBe 1

        // A second invoice to the same customer is classified from the remembered answer, with no new question.
        invoices.importFromSource(
            TestInvoices.sale(
                "E-2026-12",
                "2026-11-20",
                10_000,
                2_700,
                customerCountry = null,
                customerTaxNumber = null,
                customerStatus = null,
            ),
            "test",
        )
        count("question", "kind = 'SUPPLIER_VAT_TREATMENT'") shouldBe 1
        filings.refreshAll()

        val filing = current(FilingKind.VAT_RETURN, november)
        filing.state shouldBe FilingState.AWAITING_APPROVAL
        // Row 2 in thousand forints: 32 400 + 2 700 = 35 100 → 35 000.
        filing.payableHuf!!.amount.compareTo(bd(35_000)) shouldBe 0
    }

    // The owner's words: the "blocked return" alert "stays after the return is no longer blocked". Close it when the cause goes.
    @Test
    fun `a blocked return's alert closes once a new version is no longer blocked`() {
        invoices.importFromSource(
            TestInvoices.sale(
                "E-2026-11",
                "2026-11-03",
                120_000,
                32_400,
                customerCountry = null,
                customerTaxNumber = null,
                customerStatus = null,
            ),
            "test",
        )
        filings.refreshAll()
        val blocked = current(FilingKind.VAT_RETURN, november)
        count("alert", "code = 'FILING_BLOCKED' and subject_id = '${blocked.id}' and acked_at is null") shouldBe 1

        val question =
            jdbc
                .sql("select id from question where kind = 'SUPPLIER_VAT_TREATMENT' and status = 'OPEN'")
                .query(UUID::class.java)
                .single()
        mockMvc
            .post("/api/v1/questions/$question/answer") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"answer":"DOMESTIC_SALE"}"""
            }.andExpect { status { isOk() } }
        settle()
        filings.refreshAll()

        current(FilingKind.VAT_RETURN, november).state shouldBe FilingState.AWAITING_APPROVAL
        count("alert", "code = 'FILING_BLOCKED' and acked_at is null") shouldBe 0
    }

    @Test
    fun `a blocked return blocked again by a new version keeps one open alert, the new version's`() {
        invoices.importFromSource(
            TestInvoices.sale(
                "E-2026-11",
                "2026-11-03",
                120_000,
                32_400,
                customerCountry = null,
                customerTaxNumber = null,
                customerStatus = null,
            ),
            "test",
        )
        filings.refreshAll()
        invoices.importFromSource(
            TestInvoices.sale(
                "E-2026-12",
                "2026-11-20",
                10_000,
                2_700,
                customerCountry = null,
                customerTaxNumber = null,
                customerStatus = null,
            ),
            "test",
        )
        filings.refreshAll()

        val again = current(FilingKind.VAT_RETURN, november)
        again.state shouldBe FilingState.BLOCKED
        jdbc
            .sql("select subject_id from alert where code = 'FILING_BLOCKED' and acked_at is null")
            .query(UUID::class.java)
            .list() shouldBe listOf(again.id.value)
    }

    @Test
    fun `recomputing with unchanged inputs creates no new version`() {
        val before = count("filing")

        filings.refreshAll().created shouldBe 0
        filings.refreshAll().created shouldBe 0

        count("filing") shouldBe before
    }

    @Test
    fun `a change after submission keeps the submitted return and proposes a self-revision`() {
        invoices.importFromSource(sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        val id = invoiceId("E-2026-11")
        classifyAsDomesticSale(id, 120_000, 32_400)
        filings.refreshAll()
        val submitted = current(FilingKind.VAT_RETURN, november)
        mockMvc
            .post("/api/v1/filings/${submitted.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${submitted.id}"))
            }.andExpect { jsonPath("$.state") { value("APPROVED") } }
        mockMvc
            .post("/api/v1/filings/${submitted.id}/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${submitted.id}"))

                contentType = MediaType.APPLICATION_JSON
                content = """{"submissionRef":"26-0001"}"""
            }.andExpect { jsonPath("$.state") { value("SUBMITTED") } }

        patchLines(id, 200_000, 54_000).andExpect { status { isBadRequest() } }
        classifyAsDomesticSale(id, 200_000, 54_000, reason = "the paper invoice says 200 000").andExpect {
            status { isOk() }
            jsonPath("$.filingImpact[0].outcome") { value("SELF_REVISION_NEEDED") }
            jsonPath("$.filingImpact[0].alertId") { isString() }
        }

        val revision = current(FilingKind.VAT_RETURN, november)
        revision.revisesFilingId shouldBe submitted.id
        revision.state shouldBe FilingState.AWAITING_APPROVAL
        revision.payableHuf!!.amount.compareTo(bd(54_000)) shouldBe 0
        filings.get(submitted.id).state shouldBe FilingState.SUBMITTED
        // Compared row by row with the filed return (core SelfRevision), not just by hash; no surcharge without a sourced base rate.
        val message =
            jdbc
                .sql(
                    "select message || ' ' || details::text from alert where code = 'SELF_REVISION_NEEDED'",
                ).query(String::class.java)
                .single()
        message shouldContain "Change in VAT payable: 22\u00A0HUF thousand"
        message shouldContain "surcharge is not computed"
        // A NAV-reported value was corrected: the owner is asked for a modifying invoice.
        count("alert", "code = 'NAV_INVOICE_CORRECTED' and severity = 'WARNING'") shouldBe 1
        count("question", "kind = 'SELF_REVISION' and status = 'OPEN'") shouldBe 1

        filings.approve(revision.id, "WEB", "test", null)
        filings.markSubmitted(revision.id, "26-0002", "test")
        filings.get(submitted.id).state shouldBe FilingState.SUPERSEDED
    }

    @Test
    fun `a filing built on provisional rule values is approved only with the typed confirmation`() {
        val computed =
            ComputedFiling(
                kind = FilingKind.CONTRIBUTIONS_2658,
                periodStart = LocalDate.parse("2027-01-01"),
                periodEnd = LocalDate.parse("2027-03-31"),
                required = true,
                result = mapOf("form" to "2758"),
                inputsHash = "a".repeat(64),
                resultHash = "b".repeat(64),
                issues = emptyList(),
                provisionalInputs = listOf("minimumWage (bejelentett megállapodás)"),
                deadline = LocalDate.parse("2027-04-12"),
                payableHuf = bd(1000),
                payments = emptyList(),
            )
        val filing = repo.insert(computed, 1, FilingState.AWAITING_APPROVAL, null)

        mockMvc
            .post("/api/v1/filings/${filing.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))
            }.andExpect { status { isBadRequest() } }
        mockMvc
            .post("/api/v1/filings/${filing.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"confirmation":"előzetes adatokkal jóváhagyom"}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.state") { value("APPROVED") }
                jsonPath("$.approvedVia") { value("WEB") }
            }
    }

    @Test
    fun `revenue credited in September and linked to its invoice gives the Q3 SZJA advance and contributions`() {
        // Net 4 000 000 at 45% cost ratio: income 2 200 000, less the 2026 tax-free part 1 936 800 (6 × 322 800) = 263 200 taxable.
        invoices.importFromSource(sale("E-2026-08", "2026-08-28", 4_000_000, 1_080_000), "test")
        classifyAsDomesticSale(invoiceId("E-2026-08"), 4_000_000, 1_080_000)
        mockMvc.multipart("/api/v1/bank-imports") {
            idempotencyKey()

            file(
                MockMultipartFile(
                    "file",
                    "sep.csv",
                    "text/csv",
                    """
                    Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
                    TOPUP,Current,2026-09-10 10:00:00,2026-09-10 10:00:05,Payment from Ismeretlen Bt,5080000.00,0.00,HUF,COMPLETED,5080000.00
                    """.trimIndent().toByteArray(),
                ),
            )
            param("accountId", firstBankAccount())
        }
        val credit = jdbc.sql("select id from bank_transaction").query(UUID::class.java).single()

        filings.refreshAll()
        // An incoming payment from a payer not on any invoice may be revenue, so the quarter cannot be computed yet.
        current(FilingKind.CONTRIBUTIONS_2658, LocalDate.parse("2026-07-01")).let {
            it.state shouldBe FilingState.BLOCKED
            it.issues.filter(Issue::blocking).map(Issue::code) shouldContainExactly listOf("CREDIT_UNREVIEWED")
        }

        mockMvc
            .patch("/api/v1/bank-transactions/$credit") {
                ifMatch(mockMvc.bankTransactionETag(credit))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"REVENUE","invoiceId":"${invoiceId("E-2026-08")}"}"""
            }.andExpect { status { isOk() } }
        filings.refreshAll()

        val q3 = current(FilingKind.CONTRIBUTIONS_2658, LocalDate.parse("2026-07-01"))
        q3.state shouldBe FilingState.AWAITING_APPROVAL
        q3.payments shouldHaveSize 3
        q3.payments.first { it.taxType == TaxType.SZJA }.let {
            it.account shouldBe "10032000-06056353"
            it.amountHuf.compareTo(bd(39_480)) shouldBe 0
        }
        q3.payableHuf!!.amount.compareTo(q3.payments.fold(BigDecimal.ZERO) { a, p -> a + p.amountHuf }) shouldBe 0
        q3.deadline shouldBe LocalDate.parse("2026-10-12")
    }

    /** The owner's words: today the alert says "inputs changed" with equal amounts and no details; it must name the blocker and the fix. */
    @Test
    fun `when the new version of an approved return is blocked, its one alert names what blocks it and how to fix it`() {
        invoices.importFromSource(sale("E-2026-21", "2026-11-03", 120_000, 32_400), "test")
        classifyAsDomesticSale(invoiceId("E-2026-21"), 120_000, 32_400)
        filings.refreshAll()
        val approved = current(FilingKind.VAT_RETURN, november)
        mockMvc
            .post("/api/v1/filings/${approved.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${approved.id}"))
            }.andExpect { jsonPath("$.state") { value("APPROVED") } }

        // A sale core cannot classify arrives for the same month: the new version cannot be completed.
        invoices.importFromSource(
            TestInvoices.source(
                direction = InvoiceDirection.OUTBOUND,
                number = "E-2026-22",
                issue = "2026-11-05",
                supplier = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                customer = Triple("Example Newcomer Kft", null, null),
                customerStatus = null,
                amounts = TestInvoices.Amounts(bd(50_000), bd(13_500), bd("0.27")),
            ),
            "test",
        )
        filings.refreshAll()

        val revision = current(FilingKind.VAT_RETURN, november)
        revision.state shouldBe FilingState.BLOCKED
        val alerts =
            jdbc
                .sql("select code, message, details::text as details from alert where subject_id = :id and acked_at is null")
                .param("id", revision.id.value)
                .query { rs, _ -> Triple(rs.getString("code"), rs.getString("message"), rs.getString("details")) }
                .list()
        alerts.map { it.first } shouldContainExactly listOf("SELF_REVISION_NEEDED")
        val (_, message, details) = alerts.single()
        message shouldContain "v${revision.version} cannot be completed"
        message shouldContain "fix"
        message shouldNotContain "new: 0"
        details shouldContain "E-2026-22"
        count("question", "kind = 'SELF_REVISION' and status = 'OPEN'") shouldBe 0

        // Fixed: the version that can be completed is compared with the approved one, as promised.
        classifyAsDomesticSale(invoiceId("E-2026-22"), 50_000, 13_500)
        filings.refreshAll()
        val completed = current(FilingKind.VAT_RETURN, november)
        completed.state shouldBe FilingState.AWAITING_APPROVAL
        completed.revisesFilingId shouldBe approved.id
        count("alert", "code = 'SELF_REVISION_NEEDED' and acked_at is null and subject_id = '${completed.id}'") shouldBe 1
        count("alert", "acked_at is null and subject_id = '${revision.id}'") shouldBe 0
        count("question", "kind = 'SELF_REVISION' and status = 'OPEN' and subject_id = '${completed.id}'") shouldBe 1
    }
}
