package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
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
 * A purchase whose line VAT is not net × rate stops its VAT period until it is settled (the owner's
 * decision, 2026-12-29: that is how 0 VAT got into a confirmed return); a sale keeps the warning.
 * Invented suppliers and numbers.
 */
class VatAmountMismatchIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var inputs: FilingInputs

    @Autowired lateinit var filingService: FilingService

    @Autowired lateinit var filings: Filings

    private val march = LocalDate.parse("2026-03-01") to LocalDate.parse("2026-03-31")

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json(start = "2026-01-01")
            }.andExpect { status { isOk() } }
        settle()
    }

    /** [invoice] with its one line's VAT 0, while the header keeps its VAT. */
    private fun lineVatZero(invoice: SourceInvoice) =
        invoice.copy(lines = invoice.lines.map { it.copy(vatAmount = BigDecimal.ZERO, vatHuf = BigDecimal.ZERO) })

    private fun marchIssues() = inputs.vatLines(march.first, march.second).issues

    @Test
    fun `a purchase with line VAT 0 at 27 percent against a header VAT blocks its period`() {
        invoices.importFromSource(lineVatZero(TestInvoices.purchase("BV-2026-0301", "2026-03-05", 10_000, 2_700)), "test")
        settle()

        marchIssues().filter { it.blocking }.map { it.code } shouldContain "VAT_AMOUNT_MISMATCH"
        filingService.refreshAll()
        filings.versions(FilingKind.VAT_RETURN, march.first).first().state shouldBe FilingState.BLOCKED
    }

    @Test
    fun `a sale with line VAT 0 at 27 percent against a header VAT keeps a warning that does not block`() {
        invoices.importFromSource(lineVatZero(TestInvoices.sale("KV-2026-0302", "2026-03-06", 10_000, 2_700)), "test")
        settle()

        val issues = marchIssues()
        issues.filterNot { it.blocking }.map { it.code } shouldContain "VAT_AMOUNT_MISMATCH"
        issues.filter { it.blocking }.map { it.code } shouldNotContain "VAT_AMOUNT_MISMATCH"
    }
}
