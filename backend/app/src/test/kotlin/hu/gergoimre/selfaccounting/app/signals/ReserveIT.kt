package hu.gergoimre.selfaccounting.app.signals

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import io.kotest.matchers.bigdecimal.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.util.UUID

/** The Overview's "To set aside" and the reserve alert are one figure, worked out once. */
class ReserveIT : IntegrationTest() {
    @Autowired lateinit var signals: SignalService

    @Autowired lateinit var invoices: InvoiceService

    @BeforeEach
    fun history() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
        sale("SALE-2026-031", "2026-12-04", 400_000, 108_000, paidOn = "2026-12-10")
    }

    /** A December sale, paid by bank transfer and booked as revenue. */
    private fun sale(
        number: String,
        delivery: String,
        net: Long,
        vat: Long,
        paidOn: String,
    ) {
        invoices.importFromSource(TestInvoices.sale(number, delivery, net, vat), "system")
        val invoiceId =
            jdbc
                .sql("select id from invoice where invoice_number = ?")
                .param(number)
                .query(UUID::class.java)
                .single()
        val statement =
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            TRANSFER,Current,$paidOn 09:00:00,$paidOn 10:00:00,From Example Client,${net + vat}.00,0.00,HUF,COMPLETED,${net + vat}.00
            """.trimIndent()
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "$number.csv", "text/csv", statement.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        val row =
            jdbc
                .sql("select id from bank_transaction where booked_at::date = ?::date")
                .param(paidOn)
                .query(UUID::class.java)
                .single()
        val version =
            jdbc
                .sql("select version from bank_transaction where id = ?")
                .param(row)
                .query(Int::class.java)
                .single()
        mockMvc
            .patch("/api/v1/bank-transactions/$row") {
                ifMatch("\"$version\"")
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"REVENUE","invoiceId":"$invoiceId","remember":false}"""
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun overviewTotal(): BigDecimal {
        val body =
            mockMvc
                .get("/api/v1/dashboard")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        return BigDecimal(JsonPath.read<String>(body, "$.reserve.totalHuf.amount"))
    }

    private fun alertTotal(): BigDecimal =
        jdbc
            .sql("select message_params ->> 'total' from alert where code = 'RESERVE_RECOMMENDATION' and acked_at is null")
            .query(String::class.java)
            .single()
            .let(::BigDecimal)

    private fun telegramMessages(): Int = count("notification", "dedupe_key like 'alert:%'")

    @Test
    fun `the Overview says how its HIPA part is worked out, in the owner's language`() {
        val english =
            mockMvc
                .get("/api/v1/dashboard")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val hungarian =
            mockMvc
                .get("/api/v1/dashboard") { header("Accept-Language", "hu") }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString

        JsonPath.read<String>(english, "$.reserve.localBusinessTaxBasis.message") shouldContain "banded base (Local Tax Act § 39/A)"
        JsonPath.read<String>(hungarian, "$.reserve.localBusinessTaxBasis.message") shouldContain "sávos adóalappal (Htv. 39/A. §)"
    }

    @Test
    fun `the reserve alert asks to set aside what the Overview shows`() {
        signals.raise()

        overviewTotal() shouldBeGreaterThan BigDecimal.ZERO
        alertTotal().compareTo(overviewTotal()) shouldBe 0
    }

    @Test
    fun `the open reserve alert follows the Overview as money comes in, without a second message`() {
        signals.raise()
        val before = alertTotal()
        val messages = telegramMessages()

        sale("SALE-2026-032", "2026-12-18", 300_000, 81_000, paidOn = "2026-12-22")
        signals.raise()

        alertTotal() shouldBeGreaterThan before
        alertTotal().compareTo(overviewTotal()) shouldBe 0
        count("alert", "code = 'RESERVE_RECOMMENDATION'") shouldBe 1
        telegramMessages() shouldBe messages
    }

    private fun alertMessage(): String =
        jdbc
            .sql("select message from alert where code = 'RESERVE_RECOMMENDATION' and acked_at is null")
            .query(String::class.java)
            .single()

    /** The owner's words: the alert says "now" days later; one alert whose figure follows the reserve. */
    @Test
    fun `the reserve alert never says now, as it may be read days after it was raised`() {
        signals.raise()

        alertMessage() shouldStartWith "Keep "
        alertMessage() shouldNotContain " now"
    }

    @Test
    fun `the reserve alert follows a HIPA advance the owner records, without waiting for the morning run`() {
        signals.raise()
        val before = overviewTotal()

        mockMvc
            .put("/api/v1/filings/hipa-advance/2026") {
                ifMatch(mockMvc.currentETag("/api/v1/filings/hipa-advance/2026"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"amountHuf":{"amount":"5000","currency":"HUF"}}"""
            }.andExpect { status { isOk() } }
        settle()

        overviewTotal() shouldNotBe before
        alertTotal().compareTo(overviewTotal()) shouldBe 0
        count("alert", "code = 'RESERVE_RECOMMENDATION'") shouldBe 1
    }

    @Test
    fun `the reserve alert follows a change of the profile, without waiting for the morning run`() {
        signals.raise()
        val before = overviewTotal()

        mockMvc
            .put("/api/v1/profile") {
                ifMatch(mockMvc.currentETag("/api/v1/profile"))
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json(start = "2026-03-01", reason = "Earlier start")
            }.andExpect { status { isOk() } }
        settle()

        overviewTotal() shouldNotBe before
        alertTotal().compareTo(overviewTotal()) shouldBe 0
    }
}
