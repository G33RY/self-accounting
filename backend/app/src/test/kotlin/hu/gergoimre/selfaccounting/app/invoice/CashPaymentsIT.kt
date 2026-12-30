package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** The owner's words: "it was payed but never in a bank transcation but in cash." (invented data) */
class CashPaymentsIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var filings: FilingService

    @Autowired
    lateinit var filingRepo: Filings

    @Autowired
    lateinit var inputs: FilingInputs

    @Autowired
    lateinit var profiles: ProfileService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    /** A sale of [net] + 27% VAT, classified by the owner, so its payments are revenue. */
    private fun sale(
        number: String,
        delivery: String,
        net: Long,
    ): UUID {
        val vat = net * 27 / 100
        invoices.importFromSource(TestInvoices.sale(number, delivery, net, vat), "test")
        val id =
            jdbc
                .sql("select id from invoice where invoice_number = :n")
                .param("n", number)
                .query(UUID::class.java)
                .single()
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"vatRate":0.27,"netAmount":$net,"vatAmount":$vat,""" +
                    """"grossAmount":${net + vat},"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        return id
    }

    private fun invoice(
        id: UUID,
        language: String = "en",
    ): JsonNode =
        json.read(
            mockMvc
                .get("/api/v1/invoices/$id") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
            JsonNode::class.java,
        )

    private fun recordCash(
        id: UUID,
        date: String,
        amount: String,
        language: String = "en",
        beforeIssueConfirmed: Boolean? = null,
    ) = mockMvc.post("/api/v1/invoices/$id/cash-payments") {
        idempotencyKey()
        ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
        header(HttpHeaders.ACCEPT_LANGUAGE, language)
        contentType = MediaType.APPLICATION_JSON
        val confirmed = beforeIssueConfirmed?.let { ""","beforeIssueConfirmed":$it""" }.orEmpty()
        content = """{"date":"$date","amount":{"amount":"$amount","currency":"HUF"}$confirmed}"""
    }

    private fun revenueYearToDate(): BigDecimal {
        val body =
            mockMvc
                .get("/api/v1/dashboard")
                .andReturn()
                .response.contentAsString
        return BigDecimal(json.read(body, JsonNode::class.java)["year"]["revenueYearToDate"]["amount"].asString())
    }

    private fun dashboard(): JsonNode =
        json.read(
            mockMvc
                .get("/api/v1/dashboard")
                .andReturn()
                .response.contentAsString,
            JsonNode::class.java,
        )

    private fun revenueBetween(
        from: String,
        to: String,
    ): BigDecimal =
        inputs
            .revenue(checkNotNull(profiles.current()).profile, LocalDate.parse(from), LocalDate.parse(to))
            .items
            .fold(BigDecimal.ZERO) { sum, item -> sum + item.netAmountHuf.amount }

    private fun JsonNode.money(): BigDecimal = BigDecimal(this["amount"].asString())

    private fun importCredit(
        date: String,
        amount: String,
        payer: String,
    ) {
        mockMvc.multipart("/api/v1/bank-imports") {
            idempotencyKey()
            file(
                MockMultipartFile(
                    "file",
                    "statement.csv",
                    "text/csv",
                    """
                    Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
                    TOPUP,Current,$date 10:00:00,$date 10:00:05,Payment from $payer,$amount,0.00,HUF,COMPLETED,$amount
                    """.trimIndent().toByteArray(),
                ),
            )
            param("accountId", firstBankAccount())
        }
        settle()
    }

    @Test
    fun `a sales invoice paid only in cash counts in the revenue since the start of the year from its cash date`() {
        val id = sale("EX-2026-101", "2026-08-10", 200_000)
        revenueYearToDate().compareTo(BigDecimal.ZERO) shouldBe 0

        recordCash(id, "2026-08-14", "254000").andExpect {
            status { isOk() }
            jsonPath("$.cashPayments.payments[0].date") { value("2026-08-14") }
        }

        revenueYearToDate().compareTo(bd(200_000)) shouldBe 0
        revenueBetween("2026-08-01", "2026-08-13").compareTo(BigDecimal.ZERO) shouldBe 0
        revenueBetween("2026-08-14", "2026-08-14").compareTo(bd(200_000)) shouldBe 0
        count("audit_log", "action = 'INVOICE_CASH_PAYMENT_RECORDED'") shouldBe 1
    }

    @Test
    fun `the invoice list and the invoice's page say the same of what is unpaid, counting bank credits and cash together`() {
        val split = sale("EX-2026-108", "2026-09-01", 200_000)
        // Issued after the credit, which therefore cannot pay it: the credit is the first sale's alone.
        val partly = sale("EX-2026-109", "2026-09-10", 50_000)
        importCredit("2026-09-05", "127000.00", "Ügyfél Kft")
        listed("EX-2026-108") shouldBe ("PART_PAID" to "127000")
        open(split) shouldBe "127000"

        recordCash(split, "2026-09-20", "127000").andExpect { status { isOk() } }
        recordCash(partly, "2026-09-21", "13500").andExpect { status { isOk() } }

        listed("EX-2026-108") shouldBe ("PAID" to "0")
        open(split) shouldBe "0"
        listed("EX-2026-109") shouldBe ("PART_PAID" to "50000")
        open(partly) shouldBe "50000"
        unpaidSales() shouldBe listOf("EX-2026-109")
    }

    @Test
    fun `the invoice's page shows whether it is paid, as the invoice list does`() {
        val id = sale("EX-2026-110", "2026-09-01", 200_000)
        importCredit("2026-09-05", "127000.00", "Ügyfél Kft")
        invoice(id)["payment"].let {
            it["status"].asString() shouldBe "PART_PAID"
            it["unpaid"].money().compareTo(bd(127_000)) shouldBe 0
        }

        recordCash(id, "2026-09-20", "127000").andExpect { status { isOk() } }

        invoice(id)["payment"].let {
            it["status"].asString() shouldBe "PAID"
            it["unpaid"].money().compareTo(BigDecimal.ZERO) shouldBe 0
        }
    }

    @Test
    fun `a paid sale says how it was paid last, by the bank on the credit's day, in cash on the cash day`() {
        val id = sale("EX-2026-111", "2026-09-01", 200_000)
        importCredit("2026-09-05", "127000.00", "Ügyfél Kft")
        lastPayment("EX-2026-111") shouldBe ("BANK" to "2026-09-05")

        recordCash(id, "2026-09-20", "127000").andExpect { status { isOk() } }

        lastPayment("EX-2026-111") shouldBe ("CASH" to "2026-09-20")
        invoice(id)["payment"]["lastPayment"].let { it["via"].asString() to it["date"].asString() } shouldBe ("CASH" to "2026-09-20")
    }

    @Test
    fun `an unpaid sale names no payment`() {
        sale("EX-2026-112", "2026-09-01", 200_000)

        val last =
            listedSales(
                "/api/v1/invoices?size=100",
            ).first { it["invoiceNumber"].asString() == "EX-2026-112" }["payment"]["lastPayment"]
        (last == null || last.isNull) shouldBe true
    }

    /** How the invoice list says the invoice numbered [number] was paid last: the way and the day. */
    private fun lastPayment(number: String): Pair<String, String> {
        val last = listedSales("/api/v1/invoices?size=100").first { it["invoiceNumber"].asString() == number }["payment"]["lastPayment"]
        return last["via"].asString() to last["date"].asString()
    }

    /** Status and unpaid gross of the invoice numbered [number] in the invoice list (as the bank's invoice picker reads it). */
    private fun listed(number: String): Pair<String, String?> {
        val row = listedSales("/api/v1/invoices?size=100").first { it["invoiceNumber"].asString() == number }["payment"]
        return row["status"].asString() to row["unpaid"]?.money()?.stripTrailingZeros()?.toPlainString()
    }

    private fun open(id: UUID) =
        invoice(id)["cashPayments"]["open"]
            .money()
            .stripTrailingZeros()
            .toPlainString()

    private fun unpaidSales() = listedSales("/api/v1/invoices?unpaid=true&direction=OUTBOUND").map { it["invoiceNumber"].asString() }

    private fun listedSales(url: String): List<JsonNode> =
        json
            .read(
                mockMvc
                    .get(url)
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response
                    .getContentAsString(Charsets.UTF_8),
                JsonNode::class.java,
            )["items"]
            .toList()

    @Test
    fun `the activity log names a cash payment's amount in the app's money format, in English and in Hungarian`() {
        val id = sale("EX-2026-107", "2026-08-10", 200_000)
        recordCash(id, "2026-08-14", "254000").andExpect { status { isOk() } }

        activityLines("en") shouldContain "Amount: HUF\u00A0254,000"
        activityLines("hu") shouldContain "Összeg: 254\u00A0000\u00A0Ft"
    }

    private fun activityLines(language: String): List<String> =
        json
            .read(
                mockMvc
                    .get("/api/v1/audit-log") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response
                    .getContentAsString(Charsets.UTF_8),
                JsonNode::class.java,
            )["items"]
            .toList()
            .first { it["action"].asString() == "INVOICE_CASH_PAYMENT_RECORDED" }["detailLines"]
            .toList()
            .map { it["text"]["message"].asString() }

    @Test
    fun `a sales invoice paid partly by bank and partly in cash counts once, in full, never more`() {
        val id = sale("EX-2026-102", "2026-09-01", 200_000)
        importCredit("2026-09-05", "127000.00", "Ügyfél Kft")
        invoice(id)["cashPayments"].let {
            it["paidByBank"].money().compareTo(bd(127_000)) shouldBe 0
            it["open"].money().compareTo(bd(127_000)) shouldBe 0
        }

        recordCash(id, "2026-09-20", "127000").andExpect { status { isOk() } }

        revenueYearToDate().compareTo(bd(200_000)) shouldBe 0
        invoice(id)["cashPayments"]["open"].money().compareTo(BigDecimal.ZERO) shouldBe 0
        recordCash(id, "2026-09-21", "1").andExpect { status { isBadRequest() } }
        revenueYearToDate().compareTo(bd(200_000)) shouldBe 0
        val unpaid =
            mockMvc
                .get("/api/v1/invoices?unpaid=true&direction=OUTBOUND")
                .andReturn()
                .response.contentAsString
        unpaid shouldNotContain "EX-2026-102"
        val partner = invoice(id)["partner"]["id"].asString()
        val analytics =
            mockMvc
                .get("/api/v1/partners/$partner/analytics?from=2026-01-01&to=2026-12-31&granularity=MONTH")
                .andReturn()
                .response.contentAsString
        json.read(analytics, JsonNode::class.java)["sales"]["payments"].let {
            it["paid"].asInt() shouldBe 1
            it["open"].asInt() shouldBe 0
        }
    }

    @Test
    fun `removing the cash payment removes it from the revenue`() {
        val id = sale("EX-2026-103", "2026-08-10", 200_000)
        recordCash(id, "2026-08-14", "254000").andExpect { status { isOk() } }
        val paymentId = invoice(id)["cashPayments"]["payments"][0]["id"].asString()

        mockMvc
            .post("/api/v1/invoices/$id/cash-payments/$paymentId/remove") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.cashPayments.payments.length()") { value(0) }
            }

        revenueYearToDate().compareTo(BigDecimal.ZERO) shouldBe 0
        count("audit_log", "action = 'INVOICE_CASH_PAYMENT_REMOVED'") shouldBe 1
    }

    @Test
    fun `an amount above the unpaid part is refused with the reason, in English and Hungarian`() {
        val id = sale("EX-2026-104", "2026-08-10", 200_000)

        recordCash(id, "2026-08-14", "254001").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.invoice.cashAboveOpen") }
            jsonPath("$.detail") {
                value(
                    "The most you can record is HUF\u00A0254,000, the part of this invoice still unpaid.",
                )
            }
        }
        recordCash(id, "2026-08-14", "254001", language = "hu").andExpect {
            jsonPath("$.detail") {
                value(
                    "Legfeljebb 254\u00A0000\u00A0Ft rögzíthető: ennyi még kifizetetlen a számlából.",
                )
            }
        }
        count("invoice_cash_payment") shouldBe 0
    }

    @Test
    fun `a cash day in the future is refused with the reason, in English and Hungarian, and nothing is recorded`() {
        val id = sale("EX-2026-110", "2026-12-01", 100_000)

        recordCash(id, "2026-12-28", "127000").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.invoice.cashDateFuture") }
            jsonPath("$.detail") { value("The day of a cash payment cannot be in the future: record it once the money has arrived.") }
        }
        recordCash(id, "2026-12-28", "127000", language = "hu").andExpect {
            jsonPath("$.detail") { value("A készpénzes fizetés napja nem lehet a jövőben: akkor rögzítsd, amikor a pénz megérkezett.") }
        }
        invoice(id)["cashPayments"]["payments"].toList().shouldBeEmpty()

        // Today itself is not the future.
        recordCash(id, "2026-12-27", "127000").andExpect { status { isOk() } }
    }

    @Test
    fun `a cash day before the invoice's issue date is recorded only once the owner confirms it was paid in advance`() {
        val id = sale("EX-2026-111", "2026-10-15", 100_000)

        recordCash(id, "2026-10-01", "127000").andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("error.invoice.cashBeforeIssue") }
            jsonPath("$.detail") { value("The day is before the invoice's issue date: confirm that it was paid in advance.") }
        }
        recordCash(id, "2026-10-01", "127000", language = "hu").andExpect {
            jsonPath("$.detail") { value("A nap a számla kiállítása előtti: erősítsd meg, hogy előre fizették.") }
        }
        invoice(id)["cashPayments"]["payments"].toList().shouldBeEmpty()

        recordCash(id, "2026-10-01", "127000", beforeIssueConfirmed = true).andExpect { status { isOk() } }

        invoice(id)["cashPayments"]["payments"][0]["date"].asString() shouldBe "2026-10-01"
        revenueBetween("2026-10-01", "2026-10-01").compareTo(bd(100_000)) shouldBe 0
    }

    @Test
    fun `a paid date in the future asks nothing yet, since its answer would be refused`() {
        val id = sale("EX-2026-112", "2026-12-01", 100_000)
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"paidDate":"2026-12-30"}"""
            }.andExpect { status { isOk() } }

        invoice(id)["cashPayments"]["suggestion"].isNull shouldBe true
        dashboard()["paidWithoutBankCredit"].toList().map { it["invoiceId"].asString() }.contains(id.toString()) shouldBe false
    }

    @Test
    fun `a paid date with no covering bank credit asks whether it was paid in cash, and the answer records it`() {
        val id = sale("EX-2026-105", "2026-08-10", 200_000)
        invoice(id)["cashPayments"]["suggestion"].isNull shouldBe true
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"paidDate":"2026-08-14"}"""
            }.andExpect { status { isOk() } }

        val suggestion = invoice(id)["cashPayments"]["suggestion"]
        suggestion["date"].asString() shouldBe "2026-08-14"
        suggestion["amount"].money().compareTo(bd(254_000)) shouldBe 0
        suggestion["message"].asString() shouldBe "Paid on 2026-08-14, but no bank credit matches. Was it paid in cash?"
        invoice(id, "hu")["cashPayments"]["suggestion"]["message"].asString() shouldBe
            "Fizetve: 2026-08-14, de nincs hozzá banki jóváírás. Készpénzben fizették?"
        dashboard()["paidWithoutBankCredit"].toList().map { it["invoiceId"].asString() } shouldContain id.toString()

        // The prompt's one button sends what it shows.
        recordCash(id, suggestion["date"].asString(), suggestion["amount"]["amount"].asString()).andExpect { status { isOk() } }

        invoice(id)["cashPayments"]["suggestion"].isNull shouldBe true
        revenueYearToDate().compareTo(bd(200_000)) shouldBe 0
        dashboard()["paidWithoutBankCredit"].toList().shouldBeEmpty()
    }

    @Test
    fun `cash that changes the revenue of a submitted return says so and proposes a self-revision`() {
        // Net 4 000 000 at 45% cost ratio gives Q3 an SZJA advance (FilingLifecycleIT), so the cash changes the return.
        val id = sale("EX-2026-106", "2026-08-28", 4_000_000)
        filings.refreshAll()
        val q3 = filingRepo.versions(FilingKind.CONTRIBUTIONS_2658, LocalDate.parse("2026-07-01")).first()
        filings.approve(q3.id, "WEB", "test", null)
        filings.markSubmitted(q3.id, "26-0003", "test")

        recordCash(id, "2026-09-10", "5080000").andExpect {
            status { isOk() }
            jsonPath("$.filingImpact[?(@.outcome == 'SELF_REVISION_NEEDED')].label") {
                value(org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.containsString("2026-07-01")))
            }
        }

        filings.get(q3.id).state shouldBe FilingState.SUBMITTED
        filingRepo.versions(FilingKind.CONTRIBUTIONS_2658, LocalDate.parse("2026-07-01")).first().revisesFilingId shouldBe q3.id
        jdbc
            .sql(
                "select message from alert where code = 'SELF_REVISION_NEEDED'",
            ).query(String::class.java)
            .list()
            .joinToString() shouldContain
            "2026-07-01"
    }
}
