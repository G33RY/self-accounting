package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.patch

/** The exchange-rate source is one of a fixed list (design "choice lists" §2.2 #8), so a typo is never stored. */
class InvoiceFxRateSourceIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    private fun patchSource(source: String) =
        invoices.importFromSource(TestInvoices.purchase("FX-1", "2026-12-01", 10_000, 2_700), "test").let {
            val id = jdbc.sql("select id from invoice where invoice_number = 'FX-1'").query(String::class.java).single()
            mockMvc.patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"fxRateSource":"$source","reason":"The rate came from MNB"}"""
            }
        }

    @Test
    fun `a source outside the list is refused, naming it`() {
        patchSource("MNBB").andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("error.invoice.badFxRateSource") }
            jsonPath("$.params.source") { value("MNBB") }
        }
    }

    @Test
    fun `a listed source is stored`() {
        patchSource("MNB").andExpect {
            status { isOk() }
            jsonPath("$.fxRateSource") { value("MNB") }
        }
    }
}
