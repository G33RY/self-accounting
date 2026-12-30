package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestInvoices.modifying
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.core.money.bd
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * "this is a storno invoice. it dont look likje it can handle it." — a storno or modifying invoice is
 * linked to its original, a storno that reverses its original exactly needs no review, and its VAT
 * effect lands where Áfa tv. 153/C. § (1) a) puts it. Invented suppliers and numbers.
 */
class StornoChainsIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var inputs: FilingInputs

    @Autowired lateinit var filings: Filings

    @Autowired lateinit var filingService: FilingService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json(start = "2026-01-01")
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun purchase(
        number: String,
        delivery: String,
        net: Long,
        vat: Long,
    ) = TestInvoices.purchase(number, delivery, net, vat, supplier = "Example Supplier Kft", supplierTaxNumber = "11111111-2-42")

    /** A storno of [original] issued on [issue], its every amount reversed, its delivery date the original's. */
    private fun storno(
        original: SourceInvoice,
        number: String,
        issue: String,
        vat: Long = original.vatAmount.toLong(),
        index: Int = 1,
    ): SourceInvoice {
        val reversed =
            TestInvoices
                .purchase(
                    number,
                    original.deliveryDate.toString(),
                    -original.netAmount.toLong(),
                    -vat,
                    supplier = original.supplierName!!,
                    supplierTaxNumber = original.supplierTaxNumber!!,
                ).copy(issueDate = LocalDate.parse(issue))
        return reversed.modifying(NavOperation.STORNO, original.invoiceNumber, index)
    }

    private fun import(vararg sources: SourceInvoice) {
        sources.forEach { invoices.importFromSource(it, "test") }
        settle()
    }

    private fun id(number: String): UUID =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()

    private fun status(number: String): String =
        jdbc
            .sql("select status from invoice where invoice_number = :n")
            .param("n", number)
            .query(String::class.java)
            .single()

    private fun detail(number: String): JsonNode =
        json.mapper.readTree(
            mockMvc
                .get("/api/v1/invoices/${id(number)}")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    private fun blocking(
        from: String,
        to: String,
    ) = inputs
        .vatLines(LocalDate.parse(from), LocalDate.parse(to))
        .issues
        .filter { it.blocking }
        .map { it.code }

    /** The month's VAT return as the refresh computes it now; its rows are in thousand forints. */
    private fun vatReturn(month: String): VatResultSnapshot {
        filingService.refreshAll()
        return json.mapper.convertValue(
            filings.versions(FilingKind.VAT_RETURN, LocalDate.parse("$month-01")).first().result["vat"],
            VatResultSnapshot::class.java,
        )
    }

    private fun VatResultSnapshot.tax(row: String): BigDecimal? = rows[row]?.tax

    private fun audits(action: String): Int = count("audit_log", "action = '$action'")

    @Test
    fun `acceptance 10 - a storno reversing its original exactly is confirmed without review and both are linked`() {
        val original = purchase("SZ-2026-0101", "2026-03-05", 10_000, 2_700)
        import(original, storno(original, "SZ-2026-0101-S", "2026-03-20"))

        status("SZ-2026-0101-S") shouldBe "CONFIRMED"
        audits("STORNO_AUTO_CONFIRMED") shouldBe 1
        val originalChain = detail("SZ-2026-0101")["chain"]
        originalChain["role"].asString() shouldBe "ORIGINAL"
        originalChain["cancelledBy"]["number"].asString() shouldBe "SZ-2026-0101-S"
        originalChain["cancelledBy"]["invoiceId"].asString() shouldBe id("SZ-2026-0101-S").toString()
        val stornoChain = detail("SZ-2026-0101-S")["chain"]
        stornoChain["role"].asString() shouldBe "STORNO"
        stornoChain["base"]["number"].asString() shouldBe "SZ-2026-0101"
        stornoChain["base"]["invoiceId"].asString() shouldBe id("SZ-2026-0101").toString()
        stornoChain["reversesExactly"].asBoolean() shouldBe true
        // Nothing waits for the owner: no reason to decide on, and the original says its storno is exact.
        detail("SZ-2026-0101-S")["classificationReasons"].toList() shouldBe emptyList()
        originalChain["reversesExactly"].asBoolean() shouldBe true
        blocking("2026-03-01", "2026-03-31") shouldNotContain "INVOICE_NOT_REVIEWED"
        // The list marks the original as cancelled by its storno, and nothing else.
        val listed = listed()
        listed.getValue("SZ-2026-0101")["cancelledBy"]["number"].asString() shouldBe "SZ-2026-0101-S"
        // Confirmed, so the list may say "Cancelled by storno".
        listed.getValue("SZ-2026-0101")["cancelledBy"]["status"].asString() shouldBe "CONFIRMED"
        originalChain["cancelledBy"]["status"].asString() shouldBe "CONFIRMED"
        listed.getValue("SZ-2026-0101-S")["cancelledBy"].isNull shouldBe true
    }

    /** The invoice list's entries by number. */
    private fun listed(): Map<String, JsonNode> =
        json.mapper
            .readTree(
                mockMvc
                    .get("/api/v1/invoices")
                    .andReturn()
                    .response.contentAsString,
            )["items"]
            .toList()
            .associateBy { it["invoiceNumber"].asString() }

    // StornoReviews took "the first line at that rate" when no line had the storno line's number and rate.
    @Test
    fun `a storno whose line cannot be matched to one line of its original waits for review instead of taking one line's decisions`() {
        val one = purchase("SZ-2026-0110", "2026-03-05", 10_000, 2_700)
        val line = one.lines.single()
        val original =
            one.copy(
                lines =
                    listOf(
                        line,
                        line.copy(lineNumber = 2, netAmount = bd(4_000), vatAmount = bd(1_080), netHuf = bd(4_000), vatHuf = bd(1_080)),
                    ),
                netAmount = bd(14_000),
                vatAmount = bd(3_780),
                grossAmount = bd(17_780),
            )
        import(original)
        status("SZ-2026-0110") shouldBe "CONFIRMED"
        // The owner deducts only half of the second line's VAT; the first line's is deducted in full.
        jdbc
            .sql("update invoice_vat_line set deductible_share = 0.5 where invoice_id = :id and line_no = 2")
            .param("id", id("SZ-2026-0110"))
            .update() shouldBe 1

        // One storno line reversing both lines at 27%: its totals mirror the original, but which line's share it takes is not known.
        import(storno(original, "SZ-2026-0110-S", "2026-03-20"))

        status("SZ-2026-0110-S") shouldBe "NEEDS_REVIEW"
        audits("STORNO_AUTO_CONFIRMED") shouldBe 0
    }

    @Test
    fun `acceptance 11 - a storno off by 1 Ft waits for review with STORNO_NOT_MIRROR naming rate, field, expected, actual`() {
        val original = purchase("SZ-2026-0102", "2026-03-06", 10_000, 2_700)
        import(original, storno(original, "SZ-2026-0102-S", "2026-03-21", vat = 2_699))

        status("SZ-2026-0102-S") shouldBe "NEEDS_REVIEW"
        audits("STORNO_AUTO_CONFIRMED") shouldBe 0
        val chain = detail("SZ-2026-0102-S")["chain"]
        chain["reversesExactly"].asBoolean() shouldBe false
        // The original says its storno does not reverse it exactly.
        detail("SZ-2026-0102")["chain"]["reversesExactly"].toString() shouldBe "false"
        val difference = chain["differences"].single()
        difference["rate"].asString() shouldBe "27"
        difference["field"].asString() shouldBe "VAT"
        BigDecimal(difference["expected"].asString()).compareTo(BigDecimal("-2700")) shouldBe 0
        BigDecimal(difference["actual"].asString()).compareTo(BigDecimal("-2699")) shouldBe 0
        detail("SZ-2026-0102-S")["checks"].toList().map { it["code"].asString() } shouldContain "STORNO_NOT_MIRROR"
        // The same words as the storno box, with the amounts' currency.
        detail("SZ-2026-0102-S")["checks"].single { it["code"].asString() == "STORNO_NOT_MIRROR" }["message"].asString() shouldBe
            "Storno SZ-2026-0102-S does not reverse invoice SZ-2026-0102 exactly, so it waits for your review: " +
            "on the 27% VAT lines its VAT is \u2212HUF\u00A02,699; reversing the original gives \u2212HUF\u00A02,700."
        // Waiting for review, so the original's list entry must not read as cancelled.
        listed().getValue("SZ-2026-0102")["cancelledBy"]["status"].asString() shouldBe "NEEDS_REVIEW"
    }

    @Test
    fun `acceptance 12 - a storno whose original is missing blocks with MODIFICATION_BASE_MISSING until NAV brings the original`() {
        val original = purchase("SZ-2026-0103", "2026-03-07", 10_000, 2_700)
        import(storno(original, "SZ-2026-0103-S", "2026-03-22"))

        blocking("2026-03-01", "2026-03-31") shouldContain "MODIFICATION_BASE_MISSING"
        val missing = detail("SZ-2026-0103-S")["chain"]
        missing["baseNumber"].asString() shouldBe "SZ-2026-0103"
        missing["base"].isNull shouldBe true

        import(original)

        detail("SZ-2026-0103-S")["chain"]["base"]["number"].asString() shouldBe "SZ-2026-0103"
        blocking("2026-03-01", "2026-03-31") shouldNotContain "MODIFICATION_BASE_MISSING"
    }

    @Test
    fun `acceptance 12b - a storno imported before its original is confirmed once the original arrives, audited once`() {
        val original = purchase("SZ-2026-0104", "2026-03-08", 10_000, 2_700)
        import(storno(original, "SZ-2026-0104-S", "2026-03-23"))
        status("SZ-2026-0104-S") shouldBe "NEEDS_REVIEW"

        import(original)

        status("SZ-2026-0104-S") shouldBe "CONFIRMED"
        audits("STORNO_AUTO_CONFIRMED") shouldBe 1
        blocking("2026-03-01", "2026-03-31") shouldNotContain "INVOICE_NOT_REVIEWED"
    }

    @Test
    fun `acceptance 13 - a storno issued in February of a January purchase leaves January's deduction and adds row 31 in February`() {
        val original = purchase("SZ-2026-0105", "2026-01-28", 100_000, 27_000)
        import(original, storno(original, "SZ-2026-0105-S", "2026-02-03"))

        val january = vatReturn("2026-01")
        january.rows
            .getValue("66")
            .base
            .compareTo(BigDecimal("100")) shouldBe 0
        january.tax("66")!!.compareTo(BigDecimal("27")) shouldBe 0
        january.tax("31") shouldBe null
        val february = vatReturn("2026-02")
        february.tax("31")!!.compareTo(BigDecimal("27")) shouldBe 0
        february.tax("66") shouldBe null
        val stornoChain = detail("SZ-2026-0105-S")["chain"]["correction"]
        stornoChain["periodStart"].asString() shouldBe "2026-02-01"
        stornoChain["row"].asString() shouldBe "31"
    }

    @Test
    fun `acceptance 14 - a storno issued in its original's period nets rows 64 to 66 to zero, no row 31`() {
        val original = purchase("SZ-2026-0106", "2026-03-09", 100_000, 27_000)
        import(original, storno(original, "SZ-2026-0106-S", "2026-03-24"))

        val march = vatReturn("2026-03")
        (march.tax("66") ?: BigDecimal.ZERO).compareTo(BigDecimal.ZERO) shouldBe 0
        (march.rows["66"]?.base ?: BigDecimal.ZERO).compareTo(BigDecimal.ZERO) shouldBe 0
        march.tax("31") shouldBe null
        blocking("2026-03-01", "2026-03-31") shouldNotContain "INVOICE_NOT_REVIEWED"
        detail("SZ-2026-0106-S")["chain"]["correction"]["periodStart"].asString() shouldBe "2026-03-01"
    }

    @Test
    fun `acceptance 15 - an original never counted in a return (its period blocked) gives no row 31`() {
        val original = purchase("SZ-2026-0107", "2026-01-27", 100_000, 27_000)
        import(original)
        // The original waits for review, so January's return is blocked and has never counted it.
        jdbc.sql("update invoice set status = 'NEEDS_REVIEW' where invoice_number = 'SZ-2026-0107'").update()
        import(storno(original, "SZ-2026-0107-S", "2026-02-04"))
        val stornoId = id("SZ-2026-0107-S")
        mockMvc
            .post("/api/v1/invoices/$stornoId/confirm") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$stornoId"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"override":true,"reason":"Checked against the supplier's letter"}"""
            }.andExpect { status { isOk() } }
        settle()

        blocking("2026-01-01", "2026-01-31") shouldContain "INVOICE_NOT_REVIEWED"
        inputs.vatLines(LocalDate.parse("2026-02-01"), LocalDate.parse("2026-02-28")).lines.none { it.id.contains("storno") } shouldBe true
        vatReturn("2026-02").tax("31") shouldBe null
        val correction = detail("SZ-2026-0107-S")["chain"]["correction"]
        correction["periodStart"].asString() shouldBe "2026-02-01"
        correction["row"].isNull shouldBe true
    }

    @Test
    fun `a storno whose correction period is before its original's period blocks with STORNO_PERIOD_ORDER`() {
        val original = purchase("SZ-2026-0108", "2026-03-10", 100_000, 27_000).copy(issueDate = LocalDate.parse("2026-01-30"))
        import(original, storno(original, "SZ-2026-0108-S", "2026-02-02"))

        blocking("2026-02-01", "2026-02-28") shouldContain "STORNO_PERIOD_ORDER"
    }

    @Test
    fun `acceptance 16 - a modification chain is linked in index order and each modification blocks with MODIFICATION_VAT_UNSUPPORTED`() {
        val original = purchase("SZ-2026-0109", "2026-03-11", 10_000, 2_700)
        val first = purchase("SZ-2026-0109-M1", "2026-03-11", 1_000, 270).modifying(NavOperation.MODIFY, "SZ-2026-0109", 1)
        val second = purchase("SZ-2026-0109-M2", "2026-03-11", -500, -135).modifying(NavOperation.MODIFY, "SZ-2026-0109", 2)
        import(second, original, first)

        detail("SZ-2026-0109")["chain"]["members"].toList().map { it["number"].asString() } shouldBe
            listOf("SZ-2026-0109-M1", "SZ-2026-0109-M2")
        detail("SZ-2026-0109-M2")["chain"]["role"].asString() shouldBe "MODIFICATION"
        detail("SZ-2026-0109-M2")["chain"]["base"]["number"].asString() shouldBe "SZ-2026-0109"
        status("SZ-2026-0109-M1") shouldBe "NEEDS_REVIEW"
        status("SZ-2026-0109-M2") shouldBe "NEEDS_REVIEW"
        val march = inputs.vatLines(LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-31")).issues.filter { it.blocking }
        march.filter { it.code == "MODIFICATION_VAT_UNSUPPORTED" }.map { it.params["number"] }.toSet() shouldBe
            setOf("SZ-2026-0109-M1", "SZ-2026-0109-M2")
    }

    @Test
    fun `acceptance 17 - a sales-side storno is linked and blocks with SALE_CORRECTION_PERIOD_UNSOURCED`() {
        val sale = TestInvoices.sale("E-2026-0110", "2026-03-12", 50_000, 13_500)
        val reversal =
            TestInvoices
                .sale("E-2026-0110-S", "2026-03-12", -50_000, -13_500)
                .copy(issueDate = LocalDate.parse("2026-03-25"))
                .modifying(NavOperation.STORNO, "E-2026-0110", 1)
        import(sale, reversal)

        detail("E-2026-0110-S")["chain"]["base"]["number"].asString() shouldBe "E-2026-0110"
        detail("E-2026-0110")["chain"]["cancelledBy"]["number"].asString() shouldBe "E-2026-0110-S"
        blocking("2026-03-01", "2026-03-31") shouldContain "SALE_CORRECTION_PERIOD_UNSOURCED"
    }

    @Test
    fun `a storno from another issuer with the same original number is not linked`() {
        val original = purchase("SZ-2026-0111", "2026-03-13", 10_000, 2_700)
        val other =
            TestInvoices
                .purchase(
                    "SZ-2026-0111-S",
                    "2026-03-13",
                    -10_000,
                    -2_700,
                    supplier = "Other Example Bt",
                    supplierTaxNumber = "22222222-2-42",
                ).modifying(NavOperation.STORNO, "SZ-2026-0111", 1)
        import(original, other)

        detail("SZ-2026-0111-S")["chain"]["base"].isNull shouldBe true
        detail("SZ-2026-0111")["chain"].isNull shouldBe true
    }
}
