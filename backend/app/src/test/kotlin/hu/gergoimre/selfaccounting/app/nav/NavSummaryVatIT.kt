package hu.gergoimre.selfaccounting.app.nav

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.nav.NavXml.Line
import hu.gergoimre.selfaccounting.app.nav.NavXml.Summary
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.LocalDate

/**
 * "this is a storno invoice. it dont look likje it can handle it." — a NAV invoice whose VAT is given
 * only per rate is stored with its lines carrying that VAT, so its return deducts it.
 */
class NavSummaryVatIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @Autowired
    lateinit var inputs: FilingInputs

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun lines(): List<List<String>> =
        jdbc
            .sql("select net_amount, vat_amount, gross_amount from invoice_vat_line order by line_no")
            .query { rs, _ -> (1..3).map { rs.getBigDecimal(it).stripTrailingZeros().toPlainString() } }
            .list()

    @Test
    fun `acceptance 1 - the lines carry the summary VAT of 2160, gross is net plus VAT, no VAT_AMOUNT_MISMATCH`() {
        val xml =
            NavXml.purchase("INV-2026-0042", "2026-03-10", listOf(Line("10000"), Line("-2000.05")), listOf(Summary("7999.95", "2160")))
        invoices.importFromSource(NavXml.source(xml), "test")
        settle()

        lines() shouldBe listOf(listOf("10000", "2700.02", "12700.02"), listOf("-2000.05", "-540.02", "-2540.07"))
        val march = inputs.vatLines(LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-31"))
        march.issues.map { it.code } shouldNotContain "VAT_AMOUNT_MISMATCH"
        march.lines
            .map { it.vatHuf.amount }
            .fold(BigDecimal.ZERO, BigDecimal::add)
            .compareTo(BigDecimal("2160")) shouldBe 0
    }

    @Test
    fun `acceptance 4 - lines that disagree with the summary block the period with NAV_LINES_DISAGREE_WITH_SUMMARY`() {
        val xml = NavXml.purchase("INV-2026-0043", "2026-03-11", listOf(Line("10000"), Line("2000")), listOf(Summary("12002", "3240")))
        invoices.importFromSource(NavXml.source(xml), "test")
        settle()

        val march = inputs.vatLines(LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-31"))
        march.issues.filter { it.blocking }.map { it.code } shouldContain "NAV_LINES_DISAGREE_WITH_SUMMARY"
    }
}
