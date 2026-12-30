package hu.gergoimre.selfaccounting.app.invoice

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * Some suppliers' invoices fall due on the day they are issued, because the owner pays when they are
 * issued (a card charged on the invoice), though they print no due date. The owner says so once for
 * the supplier; the app never assumes it. Every supplier, invoice and amount here is invented.
 */
class DueOnIssueIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var filings: Filings

    @Autowired lateinit var signals: SignalService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    /** A November hosting invoice of an invented German supplier, issued on [issue], printing [due] as its due date (none by default). */
    private fun hostingInvoice(
        number: String,
        issue: String = "2026-11-01",
        due: LocalDate? = null,
        currency: String = "HUF",
    ): InvoiceId {
        val amounts =
            if (currency == "HUF") {
                TestInvoices.Amounts(bd("12000"), bd(0), rate = null)
            } else {
                TestInvoices.Amounts(bd("30"), bd(0), rate = null, currency = currency)
            }
        invoices.importFromSource(
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = number,
                    issue = issue,
                    supplier = Triple("Example Hosting GmbH", null, "DE"),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = amounts,
                ).copy(supplierEuVatNumber = "DE987654321", deliveryDate = null, paymentDueDate = due),
            "test",
        )
        val id =
            InvoiceId(
                jdbc
                    .sql("select id from invoice where invoice_number = :n")
                    .param("n", number)
                    .query(UUID::class.java)
                    .single(),
            )
        patchInvoice(id, """{"billingKind":"PERIODIC","billingPeriodStart":"2026-11-01","billingPeriodEnd":"2026-11-30"}""")
        return id
    }

    private fun patchInvoice(
        id: InvoiceId,
        json: String,
    ) {
        val url = "/api/v1/invoices/$id"
        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = json
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun invoiceJson(id: InvoiceId): String =
        mockMvc
            .get("/api/v1/invoices/$id")
            .andExpect { status { isOk() } }
            .andReturn()
            .response
            .getContentAsString(Charsets.UTF_8)

    private fun partnerOf(id: InvoiceId): String = JsonPath.read(invoiceJson(id), "$.partner.id")

    private fun decide(
        partnerId: String,
        value: String?,
    ): ResultActionsDsl {
        val url = "/api/v1/partners/$partnerId"
        return mockMvc.put("$url/decisions") {
            ifMatch(mockMvc.currentETag(url))
            contentType = MediaType.APPLICATION_JSON
            content = """{"decisions":{"DUE_ON_ISSUE":${value?.let { "\"$it\"" } ?: "null"}}}"""
        }
    }

    /** The partner's due-on-issue value as the decision's answer shows it; empty when it is not set. */
    private fun dueOnIssueValues(answer: ResultActionsDsl): List<String> {
        val body =
            answer
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        return JsonPath.read(body, "$.decisions[?(@.field == 'DUE_ON_ISSUE')].value")
    }

    private fun auditLines(language: String): List<String> {
        val body =
            mockMvc
                .get("/api/v1/audit-log") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        return JsonPath.read(body, "$.items[?(@.action == 'PARTNER_DECISIONS_CHANGED')].detailLines[*].text.message")
    }

    @Test
    fun `the owner sets and clears that a supplier's invoices fall due on their issue date, and the log says it in words`() {
        val partner = partnerOf(hostingInvoice("EH-2026-0311"))

        dueOnIssueValues(decide(partner, "true")) shouldBe listOf("true")
        dueOnIssueValues(decide(partner, null)) shouldBe emptyList()

        auditLines("en") shouldContain "Invoices fall due on their issue date: – → Yes"
        auditLines("en") shouldContain "Invoices fall due on their issue date: Yes → –"
        auditLines("hu") shouldContain "A számlák a kiállítás napján esedékesek: – → Igen"
    }

    /** The supply date as the invoice page shows it. */
    private data class Supply(
        val date: String?,
        val rule: String?,
        val missing: String?,
        val dueOnIssue: Boolean,
        val message: String,
    )

    private fun supply(id: InvoiceId): Supply {
        val body = invoiceJson(id)
        return Supply(
            JsonPath.read(body, "$.supplyDate.date"),
            JsonPath.read(body, "$.supplyDate.rule"),
            JsonPath.read(body, "$.supplyDate.missing"),
            JsonPath.read(body, "$.supplyDate.dueOnIssue"),
            JsonPath.read(body, "$.supplyDate.message"),
        )
    }

    /** MNB's euro rate, 400 forints, on every working day around the invoices' issue dates. */
    private fun euroRates() {
        var day = LocalDate.parse("2026-10-26")
        while (day <= LocalDate.parse("2026-11-13")) {
            jdbc
                .sql(
                    "insert into fx_rate (id, currency, rate_date, rate, unit, source, fetched_at, created_at, updated_at) " +
                        "values (gen_random_uuid(), 'EUR', :d, 400, 1, 'MNB', :now, :now, :now)",
                ).param("now", IntegrationTest.TODAY.toOffsetDateTime())
                .param("d", day)
                .update()
            day = day.plusDays(1)
        }
    }

    /** The newest November VAT return. */
    private fun novemberVat() = filings.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()

    /** The open supply-date alert's lines, empty when none is open. */
    private fun supplyDateAlertDetails(): List<String> =
        jdbc
            .sql("select details::text from alert where code = 'SUPPLY_DATE_MISSING' and acked_at is null")
            .query(String::class.java)
            .list()
            .filterNotNull()

    @Test
    fun `a periodic invoice without a due date waits for it, then takes its issue date once its supplier's invoices fall due on issue`() {
        euroRates()
        val id = hostingInvoice("EH-2026-0401", currency = "EUR")
        supply(id).let {
            it.date shouldBe null
            it.missing shouldBe "DUE_DATE"
        }
        invoices.get(id).netHuf shouldBe null

        decide(partnerOf(id), "true").andExpect { status { isOk() } }
        settle()

        // Issued and due on 1 November, before the period ends on 30 November: Áfa tv. 58. § (1a) a), the issue date.
        supply(id).let {
            it.date shouldBe "2026-11-01"
            it.rule shouldBe "PERIOD_ISSUE_DATE"
            it.missing shouldBe null
            it.dueOnIssue shouldBe true
        }
        // A periodic supply converts at its issue date's rate (80. § (1) b)): 30 EUR at 400.
        invoices
            .get(id)
            .netHuf
            ?.amount
            ?.compareTo(BigDecimal("12000")) shouldBe 0
    }

    @Test
    fun `a due date printed on the invoice wins over the owner's due-on-issue decision`() {
        val id = hostingInvoice("EH-2026-0402", due = LocalDate.parse("2026-12-05"))

        decide(partnerOf(id), "true").andExpect { status { isOk() } }
        settle()

        supply(id).let {
            it.date shouldBe "2026-12-05"
            it.rule shouldBe "PERIOD_DUE_DATE"
            it.dueOnIssue shouldBe false
        }
    }

    @Test
    fun `setting the decision clears the invoice's alert line and refreshes its VAT return, and clearing it brings both back`() {
        val id = hostingInvoice("EH-2026-0403")
        signals.raise()
        supplyDateAlertDetails().single().let {
            it shouldContain "EH-2026-0403"
            // The line names the setting that would settle it.
            it shouldContain "If this supplier's invoices are always due on their issue date (charged when issued), say so once"
        }
        novemberVat().issues.map { it.code } shouldContain "SUPPLY_DATE_UNKNOWN"
        val partner = partnerOf(id)

        decide(partner, "true").andExpect { status { isOk() } }
        settle()

        supplyDateAlertDetails() shouldBe emptyList()
        novemberVat().let {
            it.issues.map { issue -> issue.code } shouldNotContain "SUPPLY_DATE_UNKNOWN"
            it.inputInvoiceIds shouldContain id
        }

        decide(partner, null).andExpect { status { isOk() } }
        settle()

        supplyDateAlertDetails().single() shouldContain "EH-2026-0403"
        novemberVat().let {
            it.issues.map { issue -> issue.code } shouldContain "SUPPLY_DATE_UNKNOWN"
            it.inputInvoiceIds shouldNotContain id
        }
    }

    @Test
    fun `the due-on-issue decision takes only yes, and no is said by clearing it`() {
        val partner = partnerOf(hostingInvoice("EH-2026-0312"))

        decide(partner, "false").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.partner.decisionInvalid") }
        }
    }
}
