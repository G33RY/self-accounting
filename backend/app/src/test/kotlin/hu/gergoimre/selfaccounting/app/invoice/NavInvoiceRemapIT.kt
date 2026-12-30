package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.nav.NavXml
import hu.gergoimre.selfaccounting.app.nav.NavXml.Line
import hu.gergoimre.selfaccounting.app.nav.NavXml.Summary
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

/**
 * "this is a storno invoice. it dont look likje it can handle it." — NAV invoices stored before line
 * VAT was taken from the per-rate summary carry VAT 0 on their lines; the remap job reads their stored
 * NAV XML again and corrects them, once. Invented suppliers and numbers.
 */
class NavInvoiceRemapIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var inputs: FilingInputs

    @Autowired lateinit var filings: Filings

    @Autowired lateinit var requests: JobRequests

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json(start = "2026-01-01")
            }.andExpect { status { isOk() } }
        settle()
    }

    /** A NAV purchase at 27% whose lines report no VAT: 100,000 and 20,000 net, 32,400 VAT in the summary. */
    private fun importPurchase(
        number: String,
        day: String,
    ): UUID {
        val xml =
            NavXml.purchase(number, day, listOf(Line("100000"), Line("20000")), listOf(Summary("120000", "32400")))
        invoices.importFromSource(NavXml.source(xml), "test")
        settle()
        return id(number)
    }

    /** The invoice as stored before the fix: every line VAT 0, gross = net, NAV's values the same. */
    private fun damage(id: UUID) {
        jdbc
            .sql("update invoice_vat_line set vat_amount = 0, gross_amount = net_amount, vat_huf = 0 where invoice_id = :id")
            .param("id", id)
            .update()
        jdbc
            .sql("update invoice set nav_values = jsonb_set(nav_values, '{lines}', to_jsonb(:lines::text)) where id = :id")
            .param("lines", "0.27|100000|0|100000; 0.27|20000|0|20000")
            .param("id", id)
            .update()
    }

    private fun remap() {
        requests.request(REMAP_JOB)
        settle()
    }

    private fun id(number: String): UUID =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()

    /** Each stored line's net, VAT, gross and forint VAT. */
    private fun lines(id: UUID): List<List<String>> =
        jdbc
            .sql("select net_amount, vat_amount, gross_amount, vat_huf from invoice_vat_line where invoice_id = :id order by line_no")
            .param("id", id)
            .query { rs, _ -> (1..4).map { rs.getBigDecimal(it).stripTrailingZeros().toPlainString() } }
            .list()

    private fun attemptedAt(id: UUID): String =
        jdbc
            .sql(
                "select attempted_at::text from invoice_nav_remap where invoice_id = :id",
            ).param("id", id)
            .query(String::class.java)
            .single()

    private fun navLines(id: UUID): String =
        jdbc
            .sql("select nav_values ->> 'lines' from invoice where id = :id")
            .param("id", id)
            .query(String::class.java)
            .single()

    private fun version(id: UUID): Int =
        jdbc
            .sql("select version from invoice where id = :id")
            .param("id", id)
            .query(Int::class.java)
            .single()

    private fun alert(): String =
        jdbc
            .sql("select severity || '|' || message || '|' || details::text from alert where code = 'NAV_INVOICES_REMAPPED'")
            .query(String::class.java)
            .single()

    private fun blocking(
        from: String,
        to: String,
    ) = inputs
        .vatLines(LocalDate.parse(from), LocalDate.parse(to))
        .issues
        .filter { it.blocking }
        .map { it.code }

    private fun vatReturn(month: String): VatResultSnapshot =
        json.mapper.convertValue(
            filings.versions(FilingKind.VAT_RETURN, LocalDate.parse("$month-01")).first().result["vat"],
            VatResultSnapshot::class.java,
        )

    @Test
    fun `acceptance 7 - a damaged NAV invoice is corrected from its XML, audited, listed in one alert, and only once`() {
        val id = importPurchase("INV-2026-0071", "2026-03-10")
        damage(id)

        remap()

        lines(id) shouldBe listOf(listOf("100000", "27000", "127000", "27000"), listOf("20000", "5400", "25400", "5400"))
        navLines(id) shouldBe "0.27|100000|27000|127000; 0.27|20000|5400|25400"
        count("audit_log", "action = 'INVOICE_REMAPPED' and subject_id = '$id'") shouldBe 1
        val alert = alert()
        alert shouldContain "INFO|"
        alert shouldContain "INV-2026-0071"
        inputs
            .vatLines(LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-31"))
            .lines
            .sumOf { it.vatHuf.amount }
            .compareTo(BigDecimal("32400")) shouldBe 0
        val versionAfter = version(id)

        clock.advance(Duration.ofMinutes(5))
        remap()

        version(id) shouldBe versionAfter
        count("audit_log", "action = 'INVOICE_REMAPPED'") shouldBe 1
        count("invoice_nav_remap", "invoice_id = '$id'") shouldBe 1
    }

    @Test
    fun `acceptance 8 - a line VAT the owner edited is kept and named in the alert`() {
        val id = importPurchase("INV-2026-0072", "2026-03-11")
        damage(id)
        // The owner typed 5,000 on line 2 before the fix.
        jdbc
            .sql(
                "update invoice_vat_line set vat_amount = 5000, gross_amount = 25000, vat_huf = 5000 " +
                    "where invoice_id = :id and line_no = 2",
            ).param("id", id)
            .update()
        jdbc.sql("update invoice set field_sources = field_sources || '{\"lines\":\"OWNER\"}' where id = :id").param("id", id).update()

        remap()

        lines(id) shouldBe listOf(listOf("100000", "27000", "127000", "27000"), listOf("20000", "5000", "25000", "5000"))
        val alert = alert()
        alert shouldContain "INV-2026-0072"
        alert shouldContain "line 2"
    }

    @Test
    fun `acceptance 8 - an invoice whose NAV XML is missing blocks with NAV_XML_MISSING, is named in the alert and not selected again`() {
        val id = importPurchase("INV-2026-0073", "2026-03-12")
        damage(id)
        jdbc.sql("update invoice set nav_xml_key = 'nav-xml/2026/03/missing.xml' where id = :id").param("id", id).update()

        remap()

        blocking("2026-03-01", "2026-03-31") shouldContain "NAV_XML_MISSING"
        alert() shouldContain "INV-2026-0073"
        val attempted = attemptedAt(id)

        clock.advance(Duration.ofMinutes(5))
        remap()

        attemptedAt(id) shouldBe attempted
    }

    @Test
    fun `a document-sourced invoice gets NAV's lines corrected, so the NAV comparison no longer shows a difference on them`() {
        val id = importPurchase("INV-2026-0077", "2026-03-13")
        // Read from a PDF (Claude's lines right) and then reported by NAV, stored before the fix.
        jdbc
            .sql("update invoice set source = 'UPLOAD', claude_values = nav_values where id = :id")
            .param("id", id)
            .update()
        jdbc
            .sql("update invoice set nav_values = jsonb_set(nav_values, '{lines}', to_jsonb(:lines::text)) where id = :id")
            .param("lines", "0.27|100000|0|100000; 0.27|20000|0|20000")
            .param("id", id)
            .update()
        navComparisonFields(id) shouldContain "lines"

        remap()

        navComparisonFields(id).filter { it == "lines" } shouldBe emptyList()
        lines(id) shouldBe listOf(listOf("100000", "27000", "127000", "27000"), listOf("20000", "5400", "25400", "5400"))
        count("audit_log", "action = 'INVOICE_REMAPPED' and subject_id = '$id'") shouldBe 1
    }

    /** The fields the invoice page shows a NAV difference on (a document read differently from NAV). */
    private fun navComparisonFields(id: UUID): List<String> {
        val detail =
            json.mapper.readTree(
                mockMvc
                    .get("/api/v1/invoices/$id")
                    .andReturn()
                    .response.contentAsString,
            )
        return (detail["checks"].toList() + detail["findings"].toList())
            .filter { it["code"].asString() in setOf("NAV_VALUE_USED", "DIFFERS_FROM_NAV") }
            .map { it["field"].asString() }
    }

    @Test
    fun `acceptance 9 - remapping a confirmed invoice in a shadow period raises the shadow return's row 66 by the corrected VAT`() {
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"language":"en","managedFrom":"2026-12-01"}"""
            }.andExpect { status { isOk() } }
        settle()
        val id = importPurchase("INV-2026-0074", "2026-10-06")
        damage(id)
        settle()
        filingsRefresh()
        (vatReturn("2026-10").rows["66"]?.tax ?: BigDecimal.ZERO).compareTo(BigDecimal.ZERO) shouldBe 0

        remap()

        vatReturn("2026-10")
            .rows
            .getValue("66")
            .tax
            .compareTo(BigDecimal("32")) shouldBe 0
    }

    @Test
    fun `acceptance 9 - two corrected invoices in a submitted return give one self-revision proposal`() {
        val first = importPurchase("INV-2026-0075", "2026-11-03")
        val second = importPurchase("INV-2026-0076", "2026-11-04")
        damage(first)
        damage(second)
        filingsRefresh()
        // The November return was submitted before the fix, with the damaged lines in it.
        val november = filings.versions(FilingKind.VAT_RETURN, LocalDate.parse("2026-11-01")).first()
        jdbc
            .sql(
                "update filing set state = 'SUBMITTED', approved_at = now(), submitted_at = now(), " +
                    "submission_ref = '26-0001' where id = :id",
            ).param("id", november.id.value)
            .update()

        remap()

        count("question", "kind = 'SELF_REVISION' and status = 'OPEN'") shouldBe 1
        count("alert", "code = 'SELF_REVISION_NEEDED'") shouldBe 1
        vatReturn("2026-11")
            .rows
            .getValue("66")
            .tax
            .compareTo(BigDecimal("65")) shouldBe 0
    }

    private fun filingsRefresh() {
        requests.request(FILINGS_REFRESH_JOB)
        settle()
    }

    private companion object {
        const val REMAP_JOB = "nav-invoice-remap"
        const val FILINGS_REFRESH_JOB = "filings-refresh"
    }
}
