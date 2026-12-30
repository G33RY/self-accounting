package hu.gergoimre.selfaccounting.app.signals

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.util.UUID

/**
 * An invoice whose supply date cannot be determined holds back every VAT return it may belong to:
 * one alert says, per invoice, what is missing and where to answer it, and follows the answers. Such
 * an invoice waits for an answer, not for a category. Every invoice here is invented.
 */
class SupplyDateAlertIT : IntegrationTest() {
    @Autowired lateinit var signals: SignalService

    @Autowired lateinit var invoices: InvoiceService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
    }

    /** An invented Irish provider's invoice that says neither what it bills nor when it was supplied. */
    private fun foreignInvoice(
        number: String,
        issue: String = "2026-11-02",
    ): InvoiceId {
        invoices.importFromSource(
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = number,
                    issue = issue,
                    supplier = Triple("Example Cloud Ltd", null, "IE"),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(bd("40000"), bd(0), rate = null),
                ).copy(supplierEuVatNumber = "IE1234567X", deliveryDate = null, paymentDueDate = LocalDate.parse(issue).plusDays(14)),
            "test",
        )
        return InvoiceId(
            jdbc
                .sql("select id from invoice where invoice_number = :n")
                .param("n", number)
                .query(UUID::class.java)
                .single(),
        )
    }

    private fun answer(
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

    private data class OpenAlert(
        val id: UUID,
        val message: String,
        val count: String?,
        val details: List<String>,
        val subjectType: String?,
        val subjectId: String?,
    )

    /** The open supply-date alerts as the Alerts page shows them. */
    private fun openAlerts(): List<OpenAlert> {
        val body =
            mockMvc
                .get("/api/v1/alerts")
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        val all: List<Map<String, Any?>> = JsonPath.read(body, "$.items[?(@.code == 'SUPPLY_DATE_MISSING')]")
        return all.filter { it["ackedAt"] == null }.map { a ->
            @Suppress("UNCHECKED_CAST")
            val text = a["text"] as Map<String, Any?>

            @Suppress("UNCHECKED_CAST")
            val details = (a["details"] as List<Map<String, Any?>>).map { it["message"] as String }

            @Suppress("UNCHECKED_CAST")
            val params = text["params"] as Map<String, Any?>
            OpenAlert(
                UUID.fromString(a["id"] as String),
                text["message"] as String,
                params["count"]?.toString(),
                details,
                a["subjectType"] as String?,
                a["subjectId"] as String?,
            )
        }
    }

    @Test
    fun `an invoice without a supply date raises one alert that says what is missing and where to answer it`() {
        val id = foreignInvoice("EC-1001")

        signals.raise()

        val alert = openAlerts().single()
        alert.message shouldContain "Invoices without a supply date: 1"
        alert.message shouldContain "answer the question under Supply date"
        alert.details.single() shouldContain "Invoice EC-1001: it is not known whether it bills a one-off supply, a period or a prepayment"
        alert.subjectType shouldBe "invoice"
        alert.subjectId shouldBe id.toString()
    }

    @Test
    fun `an invoice waiting for its supply date is not counted among the items waiting for a category`() {
        foreignInvoice("EC-1002")

        signals.signals().singleOrNull { it.code == "UNCATEGORISED_ITEMS" } shouldBe null
    }

    @Test
    fun `the alert follows the owner's answers on the invoice pages and closes once every supply date is known`() {
        val first = foreignInvoice("EC-1003", issue = "2026-11-02")
        val second = foreignInvoice("EC-1004", issue = "2026-11-09")
        signals.raise()
        val raised = openAlerts().single()
        raised.count shouldBe "2"
        raised.details shouldHaveSize 2
        raised.subjectType shouldBe null

        answer(first, """{"billingKind":"ONE_OFF"}""")

        val followed = openAlerts().single()
        followed.id shouldBe raised.id
        followed.count shouldBe "1"
        followed.details.single() shouldContain "EC-1004"

        answer(second, """{"billingKind":"ONE_OFF"}""")

        openAlerts() shouldBe emptyList()
    }
}
