package hu.gergoimre.selfaccounting.app.partner

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.Duration

/**
 * Without NAV set up nothing is looked up: a partner's Hungarian tax number says so, rather than
 * "NAV lookup pending" for ever. The test context has no NAV credentials.
 */
class TaxpayerLookupNotSetUpIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Test
    fun `a Hungarian tax number says NAV is not set up when there is no NAV to ask`() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        invoices.importFromSource(
            TestInvoices.purchase("HK-1", "2026-10-05", 10_000, 2_700, supplier = "Example Kft", supplierTaxNumber = "11111111-2-42"),
            "test",
        )
        settle()
        clock.advance(Duration.ofMinutes(1))
        tick()

        val partner = jdbc.sql("select partner_id from invoice where invoice_number = 'HK-1'").query(String::class.java).single()
        val detail =
            json.mapper.readTree(
                mockMvc
                    .get("/api/v1/partners/$partner")
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response.contentAsString,
            )
        detail["taxpayerLookup"].asString() shouldBe "NAV_NOT_SET_UP"
    }
}
