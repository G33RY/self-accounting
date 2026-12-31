package hu.gergoimre.selfaccounting.app.filing

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.util.UUID

/**
 * Leaving the VAT scheme for the small business exemption (Áfa tv. XIII. fejezet), or selling a capital
 * asset within its adjustment period, may owe back part of the input VAT deducted on it (Áfa tv.
 * 135–136. §), on row 35 of the return. The app asks the owner and files only their answer. The owner
 * keeps the assets in the asset library, each made of purchase lines, and a sale line names the asset
 * it sells. Every document here is invented.
 */
class CapitalAssetAdjustmentIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    private val leavingOnFirstDecember =
        TestProfiles.json(
            start = "2026-06-01",
            vatStatus =
                """[{"range":{"start":"2026-06-01","end":"2026-11-30"},"value":"STANDARD"},""" +
                    """{"range":{"start":"2026-12-01","end":null},"value":"SMALL_BUSINESS_EXEMPT"}]""",
        )

    private fun saveProfile(json: String) {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = json
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun laptopBoughtInOctober() {
        invoices.importFromSource(
            TestInvoices.purchase("LAP-2026-0077", "2026-10-15", 400_000, 108_000, supplier = "Example Computers Kft"),
            "test",
        )
        settle()
    }

    private fun vatFilingId(periodStart: String): UUID =
        jdbc
            .sql(
                "select id from filing where kind = 'VAT_RETURN' and period_start = date '$periodStart' and state <> 'SUPERSEDED' " +
                    "order by version desc limit 1",
            ).query(UUID::class.java)
            .single()

    private fun storedVat(periodStart: String): String =
        mockMvc
            .get("/api/v1/filings/${vatFilingId(periodStart)}")
            .andExpect { status { isOk() } }
            .andReturn()
            .response.contentAsString

    private fun questions(periodStart: String) = mockMvc.get("/api/v1/filings/${vatFilingId(periodStart)}/capital-asset-adjustments")

    private fun answer(
        exitDate: String,
        body: String,
        version: Int = 0,
    ) = mockMvc.put("/api/v1/filings/capital-asset-adjustments/$exitDate") {
        ifMatch(ETagSupport.toETag(version))
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    @Test
    fun `leaving the VAT scheme blocks the last return in it until the owner answers, naming the purchases the app deducted`() {
        saveProfile(leavingOnFirstDecember)
        laptopBoughtInOctober()

        storedVat("2026-11-01") shouldContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        storedVat("2026-10-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        questions("2026-11-01").andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].schemeExitDate") { value("2026-12-01") }
            jsonPath("$[0].lastDayInScheme") { value("2026-11-30") }
            jsonPath("$[0].answer") { value(null) }
            jsonPath("$[0].version") { value(0) }
            jsonPath("$[0].purchases.length()") { value(1) }
            jsonPath("$[0].purchases[0].invoiceNumber") { value("LAP-2026-0077") }
            jsonPath("$[0].purchases[0].partnerName") { value("Example Computers Kft") }
            jsonPath("$[0].purchases[0].taxPoint") { value("2026-10-15") }
            jsonPath("$[0].purchases[0].deductedVatHuf.amount") { value("108000") }
        }
        questions("2026-10-01").andExpect { jsonPath("$.length()") { value(0) } }
    }

    @Test
    fun `the answer that no adjustment is due unblocks the return and leaves row 35 empty`() {
        saveProfile(leavingOnFirstDecember)
        laptopBoughtInOctober()

        answer("2026-12-01", """{"adjustment":"NONE"}""").andExpect {
            status { isOk() }
            jsonPath("$.answer.adjustment") { value("NONE") }
            jsonPath("$.version") { value(1) }
        }
        settle()

        val november = storedVat("2026-11-01")
        november shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        november shouldNotContain "\"35\""
        count("audit_log", "action = 'CAPITAL_ASSET_ADJUSTMENT_SET'") shouldBe 1
    }

    // 2665 kitöltési útmutató, 35. sor (p. 60): a payable correction with its base, in thousand forints.
    @Test
    fun `an amount the owner gives goes on row 35 with its base and adds to the tax payable`() {
        saveProfile(leavingOnFirstDecember)
        laptopBoughtInOctober()

        answer(
            "2026-12-01",
            """{"adjustment":"PAYABLE","baseHuf":{"amount":"80000","currency":"HUF"},"taxHuf":{"amount":"21600","currency":"HUF"}}""",
        ).andExpect { status { isOk() } }
        settle()

        // October's laptop deducted 108 thousand with nothing to pay, carried to November's row 82: 22 - 108 = -86.
        mockMvc.get("/api/v1/filings/${vatFilingId("2026-11-01")}").andExpect {
            jsonPath("$.result.vat.rows.35.base") { value(80) }
            jsonPath("$.result.vat.rows.35.tax") { value(22) }
            jsonPath("$.result.vat.rows.36.tax") { value(22) }
            jsonPath("$.result.vat.rows.82.tax") { value(108) }
            jsonPath("$.result.vat.rows.83.tax") { value(-86) }
        }
        storedVat("2026-11-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
    }

    @Test
    fun `an answer must be a positive tax with its base, or no adjustment, for an exit the profile has, at the version shown`() {
        saveProfile(leavingOnFirstDecember)

        fun amounts(
            base: String,
            tax: String,
        ) = """{"adjustment":"PAYABLE","baseHuf":{"amount":"$base","currency":"HUF"},"taxHuf":{"amount":"$tax","currency":"HUF"}}"""
        answer("2026-12-01", amounts("80000", "-21600")).andExpect { status { isBadRequest() } }
        answer("2026-12-01", amounts("80000", "0")).andExpect { status { isBadRequest() } }
        answer("2026-12-01", amounts("-80000", "21600")).andExpect { status { isBadRequest() } }
        answer("2026-12-01", """{"adjustment":"PAYABLE"}""").andExpect { status { isBadRequest() } }
        answer("2026-12-01", """{"adjustment":"NONE","taxHuf":{"amount":"21600","currency":"HUF"}}""")
            .andExpect { status { isBadRequest() } }
        answer("2026-11-01", """{"adjustment":"NONE"}""").andExpect { status { isNotFound() } }
        answer("2026-12-01", """{"adjustment":"NONE"}""", version = 3).andExpect { status { isConflict() } }
        answer("2026-12-01", """{"adjustment":"EXTRA_DEDUCTION"}""").andExpect { status { isBadRequest() } }
        answer(
            "2026-12-01",
            """{"adjustment":"EXTRA_DEDUCTION","baseHuf":{"amount":"80000","currency":"HUF"},""" +
                """"taxHuf":{"amount":"12000","currency":"HUF"}}""",
        ).andExpect { status { isBadRequest() } }
        count("capital_asset_adjustment_answer", "true") shouldBe 0
    }

    // 2665 kitöltési útmutató, 75. sor (p. 73): an asset's extra deductible VAT, "A korrekciós adóösszeghez adóalapot
    // nem kell szerepeltetni"; 76. sor sums rows 63–75.
    @Test
    fun `an extra deduction the owner gives goes on row 75 without a base and adds to the deductible total`() {
        saveProfile(leavingOnFirstDecember)
        laptopBoughtInOctober()

        answer("2026-12-01", """{"adjustment":"EXTRA_DEDUCTION","taxHuf":{"amount":"12000","currency":"HUF"}}""")
            .andExpect { status { isOk() } }
        settle()

        mockMvc.get("/api/v1/filings/${vatFilingId("2026-11-01")}").andExpect {
            jsonPath("$.result.vat.rows.75.base") { value(0) }
            jsonPath("$.result.vat.rows.75.tax") { value(12) }
            jsonPath("$.result.vat.rows.76.tax") { value(12) }
            jsonPath("$.result.vat.rows.35") { doesNotExist() }
        }
        storedVat("2026-11-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
    }

    @Test
    fun `changing the answer needs the version it was shown at`() {
        saveProfile(leavingOnFirstDecember)
        answer("2026-12-01", """{"adjustment":"NONE"}""").andExpect { status { isOk() } }

        answer("2026-12-01", """{"adjustment":"NONE"}""", version = 0).andExpect { status { isConflict() } }
        answer(
            "2026-12-01",
            """{"adjustment":"PAYABLE","baseHuf":{"amount":"80000","currency":"HUF"},"taxHuf":{"amount":"21600","currency":"HUF"}}""",
            version = 1,
        ).andExpect {
            status { isOk() }
            jsonPath("$.answer.taxHuf.amount") { value("21600") }
            jsonPath("$.version") { value(2) }
        }
    }

    // ---- Leaving the VAT scheme with assets in the library, and selling one (the owner's decisions of 2026-12-30 and
    // 2026-12-31: "Ask a blocking question in those two cases", "a full asset library").

    private val standardSince2021 = TestProfiles.json(start = "2021-01-01")

    /** Imports [source]; returns its id. */
    private fun imported(source: hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice): String {
        invoices.importFromSource(source, "test")
        settle()
        return jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", source.invoiceNumber)
            .query(UUID::class.java)
            .single()
            .toString()
    }

    /** Makes an asset of line 1 of [invoiceId]; returns the asset's id. */
    private fun asset(
        invoiceId: String,
        kind: String,
        inUseFrom: String,
        name: String = "Laptop",
    ): String {
        val body =
            mockMvc
                .post("/api/v1/assets") {
                    idempotencyKey()
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"invoiceId":"$invoiceId","lineNo":1,"name":"$name","kind":"$kind","inUseFrom":"$inUseFrom"}"""
                }.andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString
        settle()
        return JsonPath.read(body, "$.id")
    }

    private fun changeAsset(
        id: String,
        body: String,
    ) {
        mockMvc
            .patch("/api/v1/assets/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/assets/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect { status { isOk() } }
        settle()
    }

    /** A laptop delivered on [delivery], in the library as [kind] from [inUseFrom] (the delivery's month by default). */
    private fun laptop(
        delivery: String,
        kind: String = "ASSET",
        inUseFrom: String = delivery.take(7),
    ): String {
        val purchase = imported(TestInvoices.purchase("LAP-0077", delivery, 400_000, 108_000, supplier = "Example Computers Kft"))
        return asset(purchase, kind, inUseFrom)
    }

    /** Sale invoice [number] of 12 November 2026, its line naming [assetId] as the asset it sells. */
    private fun sale(
        assetId: String,
        number: String = "SALE-0042",
    ): String {
        val id = imported(TestInvoices.sale(number, "2026-11-12", 150_000, 40_500))
        setSaleLine(id, assetId)
        return id
    }

    private fun setSaleLine(
        saleId: String,
        assetId: String,
        status: String? = null,
    ) {
        mockMvc
            .patch("/api/v1/invoices/$saleId") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$saleId"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"billingKind":"ONE_OFF","lines":[{"description":"Used laptop","vatRate":0.27,"netAmount":"150000",""" +
                    """"vatAmount":"40500","grossAmount":"190500","vatTreatment":"DOMESTIC_SALE","soldAssetId":"$assetId"}],""" +
                    """${status?.let { "\"status\":\"$it\"," } ?: ""}"reason":"the owner sets the line as the paper document shows"}"""
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun answerSale(
        assetId: String,
        saleId: String,
        body: String,
        version: Int = 0,
    ) = mockMvc.put("/api/v1/filings/capital-asset-adjustments/sales/$assetId/$saleId") {
        ifMatch(ETagSupport.toETag(version))
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    @Test
    fun `leaving the VAT scheme lists the library's assets still in their period first, then other recent purchases`() {
        saveProfile(leavingOnFirstDecember)
        laptopBoughtInOctober()
        val laptopId = laptop("2026-07-10")
        val disposed = asset(imported(TestInvoices.purchase("CHR-0001", "2026-08-03", 80_000, 21_600)), "ASSET", "2026-08", "Chair")
        changeAsset(disposed, """{"disposed":true,"disposedOn":"2026-09-30"}""")

        questions("2026-11-01").andExpect {
            jsonPath("$[0].purchases.length()") { value(2) }
            jsonPath("$[0].purchases[0].assetId") { value(laptopId) }
            jsonPath("$[0].purchases[0].assetName") { value("Laptop") }
            jsonPath("$[0].purchases[0].capitalAsset") { value("ASSET") }
            jsonPath("$[0].purchases[0].inUseFrom") { value("2026-07") }
            jsonPath("$[0].purchases[1].invoiceNumber") { value("LAP-2026-0077") }
            jsonPath("$[0].purchases[1].assetId") { value(null) }
        }
    }

    @Test
    fun `an answer is asked again when what the question showed changes`() {
        saveProfile(leavingOnFirstDecember)
        laptopBoughtInOctober()
        answer("2026-12-01", """{"adjustment":"NONE"}""").andExpect { status { isOk() } }
        settle()
        storedVat("2026-11-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"

        laptop("2026-07-10")

        storedVat("2026-11-01") shouldContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        questions("2026-11-01").andExpect {
            jsonPath("$[0].answer") { value(null) }
            jsonPath("$[0].previousAnswer.adjustment") { value("NONE") }
            jsonPath("$[0].version") { value(1) }
        }
        answer("2026-12-01", """{"adjustment":"NONE"}""", version = 1).andExpect { status { isOk() } }
        settle()
        storedVat("2026-11-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
    }

    @Test
    fun `selling an asset within 60 months of its first use blocks the sale's return until the owner answers, naming the asset`() {
        saveProfile(TestProfiles.json())
        val laptopId = laptop("2026-07-10")
        val saleId = sale(laptopId)

        storedVat("2026-11-01") shouldContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        questions("2026-11-01").andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].kind") { value("ASSET_SALE") }
            jsonPath("$[0].asset.id") { value(laptopId) }
            jsonPath("$[0].asset.name") { value("Laptop") }
            jsonPath("$[0].sale.invoiceId") { value(saleId) }
            jsonPath("$[0].sale.invoiceNumber") { value("SALE-0042") }
            jsonPath("$[0].sale.lineNo") { value(1) }
            jsonPath("$[0].sale.taxPoint") { value("2026-11-12") }
            jsonPath("$[0].purchases.length()") { value(1) }
            jsonPath("$[0].purchases[0].invoiceNumber") { value("LAP-0077") }
            jsonPath("$[0].purchases[0].capitalAsset") { value("ASSET") }
            jsonPath("$[0].purchases[0].inUseFrom") { value("2026-07") }
            jsonPath("$[0].purchases[0].deductedVatHuf.amount") { value("108000") }
            jsonPath("$[0].answer") { value(null) }
        }

        answerSale(laptopId, UUID.randomUUID().toString(), """{"adjustment":"NONE"}""").andExpect { status { isNotFound() } }
        answerSale(laptopId, saleId, """{"adjustment":"NONE"}""").andExpect {
            status { isOk() }
            jsonPath("$.answer.adjustment") { value("NONE") }
            jsonPath("$.version") { value(1) }
        }
        settle()
        storedVat("2026-11-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        mockMvc.delete("/api/v1/assets/$laptopId").andExpect { status { isConflict() } }
    }

    @Test
    fun `an answer to a sale that was cancelled is not reused for the corrected sale`() {
        saveProfile(TestProfiles.json())
        val laptopId = laptop("2026-07-10")
        val saleId = sale(laptopId)
        answerSale(laptopId, saleId, """{"adjustment":"NONE"}""").andExpect { status { isOk() } }
        setSaleLine(saleId, laptopId, status = "CANCELLED")

        sale(laptopId, "SALE-0043")

        storedVat("2026-11-01") shouldContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        questions("2026-11-01").andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].sale.invoiceNumber") { value("SALE-0043") }
            jsonPath("$[0].answer") { value(null) }
        }
    }

    @Test
    fun `an asset sold 60 months or more after its first use raises no question, property not before 240 months`() {
        saveProfile(standardSince2021)
        val laptopId = laptop("2021-05-10")
        sale(laptopId)

        storedVat("2026-11-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
        questions("2026-11-01").andExpect { jsonPath("$.length()") { value(0) } }

        changeAsset(laptopId, """{"kind":"PROPERTY"}""")
        storedVat("2026-11-01") shouldContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
    }

    @Test
    fun `the 60 months count from the month the asset was first put to use, not from its purchase`() {
        saveProfile(standardSince2021)
        val laptopId = laptop("2021-05-10", inUseFrom = "2022-01")
        sale(laptopId)

        storedVat("2026-11-01") shouldContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"

        changeAsset(laptopId, """{"inUseFrom":"2021-11"}""")
        storedVat("2026-11-01") shouldNotContain "CAPITAL_ASSET_ADJUSTMENT_UNANSWERED"
    }

    // 2665 kitöltési útmutató, 77. sor (p. 73): the VAT in row 76 on tárgyi eszköz purchases, with its base, shown separately.
    @Test
    fun `the VAT deducted on a purchase in the asset library is shown on row 77 with its base, in the purchase's return`() {
        saveProfile(TestProfiles.json())
        laptop("2026-07-10")

        mockMvc.get("/api/v1/filings/${vatFilingId("2026-07-01")}").andExpect {
            jsonPath("$.result.vat.rows.66.tax") { value(108) }
            jsonPath("$.result.vat.rows.77.base") { value(400) }
            jsonPath("$.result.vat.rows.77.tax") { value(108) }
            jsonPath("$.result.vat.rows.76.tax") { value(108) }
        }
    }
}
