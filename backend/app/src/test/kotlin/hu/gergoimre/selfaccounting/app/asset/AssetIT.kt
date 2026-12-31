package hu.gergoimre.selfaccounting.app.asset

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestInvoices.modifying
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.util.UUID

/**
 * The VAT asset register (tárgyi eszköz, Áfa tv. 259. § 21.): the owner makes an asset of a purchase invoice line,
 * the library shows what it deducted and until when its use can still adjust that VAT, a sale line names the asset
 * it sells, and the VAT return's row 77 holds the VAT of asset purchases. Every document here is invented.
 */
class AssetIT : IntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun imported(source: SourceInvoice): String {
        invoices.importFromSource(source, "test")
        settle()
        return jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", source.invoiceNumber)
            .query(UUID::class.java)
            .single()
            .toString()
    }

    private fun laptop(number: String = "LAP-0077") =
        imported(TestInvoices.purchase(number, "2026-07-10", 400_000, 108_000, supplier = "Example Computers Kft"))

    private fun sale(number: String = "SALE-0042") = imported(TestInvoices.sale(number, "2026-11-12", 150_000, 40_500))

    private fun create(
        invoiceId: String,
        lineNo: Int? = 1,
        name: String? = "Laptop",
        kind: String? = "ASSET",
        inUseFrom: String? = "2026-07",
        key: String = UUID.randomUUID().toString(),
    ) = mockMvc.post("/api/v1/assets") {
        header("Idempotency-Key", key)
        contentType = MediaType.APPLICATION_JSON
        content =
            listOfNotNull(
                "\"invoiceId\":\"$invoiceId\"",
                lineNo?.let { "\"lineNo\":$it" },
                name?.let { "\"name\":\"$it\"" },
                kind?.let { "\"kind\":\"$it\"" },
                inUseFrom?.let { "\"inUseFrom\":\"$it\"" },
            ).joinToString(",", "{", "}")
    }

    private fun idOf(result: ResultActionsDsl): String = JsonPath.read(result.andReturn().response.contentAsString, "$.id")

    private fun asset(id: String) = mockMvc.get("/api/v1/assets/$id")

    private fun patchAsset(
        id: String,
        body: String,
        version: Int,
    ) = mockMvc.patch("/api/v1/assets/$id") {
        ifMatch(ETagSupport.toETag(version))
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    /** Sets the one line of invoice [id] as the owner would on the invoice page, with [extra] fields. */
    private fun setLine(
        id: String,
        line: String,
        status: String? = null,
    ) = mockMvc.patch("/api/v1/invoices/$id") {
        ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
        contentType = MediaType.APPLICATION_JSON
        content =
            """{"billingKind":"ONE_OFF","lines":[$line],${status?.let { "\"status\":\"$it\"," } ?: ""}""" +
            """"reason":"the owner sets the line as the paper document shows"}"""
    }

    private fun laptopLine(extra: String = "") =
        """{"description":"Laptop","vatRate":0.27,"netAmount":"400000","vatAmount":"108000","grossAmount":"508000",""" +
            """"vatTreatment":"DOMESTIC_PURCHASE"$extra}"""

    private fun saleLine(extra: String = "") =
        """{"description":"Used laptop","vatRate":0.27,"netAmount":"150000","vatAmount":"40500","grossAmount":"190500",""" +
            """"vatTreatment":"DOMESTIC_SALE"$extra}"""

    /** The owner confirms a storno NAV reported, which arrives waiting for their review. */
    private fun confirm(stornoId: String) =
        mockMvc
            .post("/api/v1/invoices/$stornoId/confirm") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$stornoId"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"override":true,"reason":"the storno reverses the invoice in full"}"""
            }.andExpect { status { isOk() } }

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

    @Test
    fun `the library lists an asset with its purchase line, the VAT it deducted and the last month of its adjustment period`() {
        val laptopId = laptop()

        val created =
            create(laptopId).andExpect {
                status { isCreated() }
                header { string("ETag", ETagSupport.toETag(1)) }
                jsonPath("$.name") { value("Laptop") }
            }
        val id = idOf(created)
        settle()

        mockMvc.get("/api/v1/assets").andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].id") { value(id) }
            jsonPath("$[0].name") { value("Laptop") }
            jsonPath("$[0].kind") { value("ASSET") }
            jsonPath("$[0].inUseFrom") { value("2026-07") }
            jsonPath("$[0].adjustmentPeriodEnd") { value("2031-06") }
            jsonPath("$[0].status") { value("IN_USE") }
            jsonPath("$[0].purchases.length()") { value(1) }
            jsonPath("$[0].purchases[0].invoiceId") { value(laptopId) }
            jsonPath("$[0].purchases[0].invoiceNumber") { value("LAP-0077") }
            jsonPath("$[0].purchases[0].partnerName") { value("Example Computers Kft") }
            jsonPath("$[0].purchases[0].lineNo") { value(1) }
            jsonPath("$[0].purchases[0].description") { value("Szolgáltatás") }
            jsonPath("$[0].purchases[0].deductedVatHuf.amount") { value("108000") }
            jsonPath("$[0].deductedVatHuf.amount") { value("108000") }
            jsonPath("$[0].deductedVatUnknown") { value(null) }
            jsonPath("$[0].noLivePurchaseLine") { value(false) }
            jsonPath("$[0].sale") { value(null) }
        }
        asset(id).andExpect {
            status { isOk() }
            header { string("ETag", ETagSupport.toETag(1)) }
            jsonPath("$.name") { value("Laptop") }
        }
        asset(UUID.randomUUID().toString()).andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/invoices/$laptopId").andExpect { jsonPath("$.lines[0].assetId") { value(id) } }

        val property = idOf(create(laptop("BLD-0001"), name = "Office", kind = "PROPERTY", inUseFrom = "2026-08"))
        asset(property).andExpect { jsonPath("$.adjustmentPeriodEnd") { value("2046-07") } }
    }

    @Test
    fun `VAT that cannot be worked out yet is shown as not known, never as 0`() {
        val laptopId = laptop()
        setLine(laptopId, laptopLine(), status = "NEEDS_REVIEW").andExpect { status { isOk() } }
        settle()

        val id = idOf(create(laptopId))

        asset(id).andExpect {
            jsonPath("$.purchases[0].deductedVatHuf") { value(null) }
            jsonPath("$.purchases[0].deductedVatUnknown") { value("INVOICE_NOT_REVIEWED") }
            jsonPath("$.deductedVatHuf") { value(null) }
            jsonPath("$.deductedVatUnknown") { value("INVOICE_NOT_REVIEWED") }
        }
    }

    @Test
    fun `an asset is made of a purchase line that is in no other asset, with a name, a kind and its month of first use`() {
        val laptopId = laptop()
        val saleId = sale()

        create(saleId).andExpect { status { isBadRequest() } }
        create(laptopId, name = " ").andExpect { status { isBadRequest() } }
        create(laptopId, name = "x".repeat(201)).andExpect { status { isBadRequest() } }
        create(laptopId, name = null).andExpect { status { isBadRequest() } }
        create(laptopId, inUseFrom = null).andExpect { status { isBadRequest() } }
        create(laptopId, kind = null).andExpect { status { isBadRequest() } }
        create(laptopId, lineNo = null).andExpect { status { isBadRequest() } }
        create(UUID.randomUUID().toString()).andExpect { status { isNotFound() } }
        create(laptopId, lineNo = 2).andExpect { status { isNotFound() } }
        count("asset", "true") shouldBe 0

        val key = UUID.randomUUID().toString()
        create(laptopId, key = key).andExpect { status { isCreated() } }
        create(laptopId, key = key).andExpect { status { isCreated() } }
        count("asset", "true") shouldBe 1
        create(laptopId, name = "Another").andExpect { status { isBadRequest() } }
        // The asset's history holds one entry: it was created once, the repeated request made nothing new.
        count("audit_log", "subject_type = 'asset'") shouldBe 1
    }

    @Test
    fun `a line the owner said is no asset cannot be made one, and the mark survives a save of the invoice`() {
        val laptopId = laptop()
        setLine(laptopId, laptopLine(",\"notAsset\":true")).andExpect { status { isOk() } }

        create(laptopId).andExpect { status { isBadRequest() } }
        mockMvc.get("/api/v1/invoices/$laptopId").andExpect { jsonPath("$.lines[0].notAsset") { value(true) } }
        setLine(laptopId, laptopLine(",\"notAsset\":true,\"assetId\":\"${UUID.randomUUID()}\"")).andExpect { status { isBadRequest() } }
    }

    @Test
    fun `making an asset moves the invoice's version on, so a page opened before cannot wipe the link`() {
        val laptopId = laptop()
        val before = mockMvc.currentETag("/api/v1/invoices/$laptopId")
        val id = idOf(create(laptopId))

        mockMvc
            .patch("/api/v1/invoices/$laptopId") {
                ifMatch(before)
                contentType = MediaType.APPLICATION_JSON
                content = """{"billingKind":"ONE_OFF","lines":[${laptopLine()}],"reason":"edited on a page opened earlier"}"""
            }.andExpect { status { isConflict() } }
        mockMvc.get("/api/v1/invoices/$laptopId").andExpect { jsonPath("$.lines[0].assetId") { value(id) } }

        // A page that read the line with its link sends it back with the rest of the line.
        setLine(laptopId, laptopLine(",\"assetId\":\"$id\"").replace("Laptop", "Laptop, 14 inch")).andExpect { status { isOk() } }
        mockMvc.get("/api/v1/invoices/$laptopId").andExpect {
            jsonPath("$.lines[0].description") { value("Laptop, 14 inch") }
            jsonPath("$.lines[0].assetId") { value(id) }
        }
    }

    @Test
    fun `a further purchase line, such as an upgrade, can be added to an asset and taken off it`() {
        val id = idOf(create(laptop()))
        val upgradeId = imported(TestInvoices.purchase("UPG-0001", "2026-09-02", 60_000, 16_200, supplier = "Example Parts Kft"))
        val saleId = sale()

        mockMvc
            .post("/api/v1/assets/$id/lines") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"invoiceId":"$saleId","lineNo":1}"""
            }.andExpect { status { isBadRequest() } }
        mockMvc
            .post("/api/v1/assets/$id/lines") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"invoiceId":"$upgradeId","lineNo":1}"""
            }.andExpect {
                status { isOk() }
                jsonPath("$.purchases.length()") { value(2) }
                jsonPath("$.purchases[1].invoiceNumber") { value("UPG-0001") }
                jsonPath("$.deductedVatHuf.amount") { value("124200") }
            }

        mockMvc.delete("/api/v1/assets/$id/lines/$upgradeId/1").andExpect {
            status { isOk() }
            jsonPath("$.purchases.length()") { value(1) }
        }
        mockMvc.get("/api/v1/invoices/$upgradeId").andExpect { jsonPath("$.lines[0].assetId") { value(null) } }
        mockMvc.delete("/api/v1/assets/$id/lines/$upgradeId/1").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `a sale line names the asset it sells, and a cancelled sale gives the asset back`() {
        val id = idOf(create(laptop()))
        val saleId = sale()

        setLine(saleId, saleLine(",\"soldAssetId\":\"$id\"")).andExpect { status { isOk() } }
        settle()
        asset(id).andExpect {
            jsonPath("$.status") { value("SOLD") }
            jsonPath("$.sale.invoiceId") { value(saleId) }
            jsonPath("$.sale.invoiceNumber") { value("SALE-0042") }
            jsonPath("$.sale.lineNo") { value(1) }
        }

        val otherSaleId = sale("SALE-0043")
        setLine(otherSaleId, saleLine(",\"soldAssetId\":\"$id\"")).andExpect { status { isBadRequest() } }
        setLine(laptop("LAP-0078"), laptopLine(",\"assetId\":\"$id\"")).andExpect { status { isBadRequest() } }
        setLine(saleId, saleLine(",\"assetId\":\"$id\"")).andExpect { status { isBadRequest() } }
        setLine(saleId, saleLine(",\"soldAssetId\":\"${UUID.randomUUID()}\"")).andExpect { status { isBadRequest() } }

        setLine(saleId, saleLine()).andExpect { status { isOk() } }
        asset(id).andExpect { jsonPath("$.status") { value("IN_USE") } }

        setLine(saleId, saleLine(",\"soldAssetId\":\"$id\"")).andExpect { status { isOk() } }
        setLine(saleId, saleLine(",\"soldAssetId\":\"$id\""), status = "CANCELLED").andExpect { status { isOk() } }
        asset(id).andExpect {
            jsonPath("$.status") { value("IN_USE") }
            jsonPath("$.sale") { value(null) }
        }
        setLine(otherSaleId, saleLine(",\"soldAssetId\":\"$id\"")).andExpect { status { isOk() } }
        asset(id).andExpect { jsonPath("$.sale.invoiceNumber") { value("SALE-0043") } }
    }

    @Test
    fun `a sale reversed by a storno gives the asset back`() {
        val id = idOf(create(laptop()))
        val saleId = sale()
        setLine(saleId, saleLine(",\"soldAssetId\":\"$id\"")).andExpect { status { isOk() } }

        val stornoId =
            imported(
                TestInvoices
                    .sale("SALE-0042-S", "2026-11-20", -150_000, -40_500)
                    .modifying(NavOperation.STORNO, "SALE-0042", 1),
            )
        confirm(stornoId)

        asset(id).andExpect {
            jsonPath("$.status") { value("IN_USE") }
            jsonPath("$.sale") { value(null) }
        }
    }

    @Test
    fun `the owner renames, re-dates or disposes of an asset only from the version shown, each change in its history`() {
        val id = idOf(create(laptop()))

        patchAsset(id, """{"name":"Work laptop"}""", version = 1).andExpect {
            status { isOk() }
            header { string("ETag", ETagSupport.toETag(2)) }
            jsonPath("$.name") { value("Work laptop") }
        }
        patchAsset(id, """{"name":"Old name"}""", version = 1).andExpect { status { isConflict() } }
        patchAsset(id, """{"name":""}""", version = 2).andExpect { status { isBadRequest() } }
        patchAsset(id, """{"inUseFrom":"2026-08","kind":"PROPERTY"}""", version = 2).andExpect {
            status { isOk() }
            jsonPath("$.adjustmentPeriodEnd") { value("2046-07") }
        }
        patchAsset(id, """{"disposed":true}""", version = 3).andExpect { status { isBadRequest() } }
        patchAsset(id, """{"disposed":true,"disposedOn":"2026-12-05"}""", version = 3).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("DISPOSED") }
            jsonPath("$.disposedOn") { value("2026-12-05") }
        }
        mockMvc.get("/api/v1/assets").andExpect { jsonPath("$[0].status") { value("DISPOSED") } }
        patchAsset(id, """{"disposed":false}""", version = 4).andExpect { jsonPath("$.status") { value("IN_USE") } }

        val saleId = sale()
        setLine(saleId, saleLine(",\"soldAssetId\":\"$id\"")).andExpect { status { isOk() } }
        patchAsset(id, """{"disposed":true,"disposedOn":"2026-12-05"}""", version = 5).andExpect { status { isBadRequest() } }

        // Created, re-dated, disposed of, disposal taken back, and sold by the sale line; the refused changes wrote nothing.
        count("audit_log", "subject_type = 'asset'") shouldBe 6
        mockMvc.get("/api/v1/assets/$id/history").andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(6) }
        }
    }

    @Test
    fun `an asset entered by mistake can be deleted until a sale names it`() {
        val laptopId = laptop()
        val id = idOf(create(laptopId))

        mockMvc.delete("/api/v1/assets/$id").andExpect { status { isNoContent() } }
        asset(id).andExpect { status { isNotFound() } }
        mockMvc.get("/api/v1/invoices/$laptopId").andExpect { jsonPath("$.lines[0].assetId") { value(null) } }

        val sold = idOf(create(laptopId))
        setLine(sale(), saleLine(",\"soldAssetId\":\"$sold\"")).andExpect { status { isOk() } }
        mockMvc.delete("/api/v1/assets/$sold").andExpect { status { isConflict() } }
    }

    @Test
    fun `an asset whose purchase is cancelled stays listed, with no purchase line left`() {
        val laptopId = laptop()
        val id = idOf(create(laptopId))

        setLine(laptopId, laptopLine(",\"assetId\":\"$id\""), status = "CANCELLED").andExpect { status { isOk() } }

        mockMvc.get("/api/v1/assets").andExpect {
            jsonPath("$.length()") { value(1) }
            jsonPath("$[0].noLivePurchaseLine") { value(true) }
            jsonPath("$[0].purchases[0].live") { value(false) }
        }
    }

    // 2665 kitöltési útmutató, 77. sor (p. 73): the VAT in row 76 on tárgyi eszköz purchases, with its base, shown separately.
    @Test
    fun `a purchase stornoed in its own period takes its VAT off row 77 too`() {
        val laptopId = laptop()
        idOf(create(laptopId))
        val stornoId =
            imported(
                TestInvoices
                    .purchase("LAP-0077-S", "2026-07-20", -400_000, -108_000, supplier = "Example Computers Kft")
                    .modifying(NavOperation.STORNO, "LAP-0077", 1),
            )
        confirm(stornoId)
        settle()

        val july = storedVat("2026-07-01")
        july shouldNotContain "ASSET_CHAIN_UNMAPPED"
        mockMvc.get("/api/v1/filings/${vatFilingId("2026-07-01")}").andExpect {
            jsonPath("$.result.vat.rows.77") { doesNotExist() }
        }
        mockMvc.get("/api/v1/assets").andExpect { jsonPath("$[0].noLivePurchaseLine") { value(true) } }
    }

    @Test
    fun `an asset made of a purchase in an approved return gives that return a revised version with row 77`() {
        val laptopId = laptop()
        val july = vatFilingId("2026-07-01")
        mockMvc
            .post("/api/v1/filings/$july/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/$july"))
            }.andExpect { status { isOk() } }

        create(laptopId).andExpect { status { isCreated() } }
        settle()

        count("filing", "kind = 'VAT_RETURN' and period_start = date '2026-07-01'") shouldBe 2
        mockMvc.get("/api/v1/filings/${vatFilingId("2026-07-01")}").andExpect {
            jsonPath("$.result.vat.rows.77.base") { value(400) }
            jsonPath("$.result.vat.rows.77.tax") { value(108) }
        }
    }

    @Test
    fun `a goods purchase not yet said to be an asset or not warns that row 77 may be incomplete, without blocking`() {
        val laptopId = laptop()
        setLine(laptopId, laptopLine(",\"supplyKind\":\"GOODS\"")).andExpect { status { isOk() } }
        settle()

        val july = storedVat("2026-07-01")
        july shouldContain "ASSET_UNDECIDED_GOODS"
        JsonPath.read<List<String>>(july, "$.issues[?(@.blocking == true)].code") shouldBe emptyList()

        setLine(laptopId, laptopLine(",\"supplyKind\":\"GOODS\",\"notAsset\":true")).andExpect { status { isOk() } }
        settle()
        storedVat("2026-07-01") shouldNotContain "ASSET_UNDECIDED_GOODS"

        setLine(laptopId, laptopLine(",\"supplyKind\":\"GOODS\"")).andExpect { status { isOk() } }
        create(laptopId).andExpect { status { isCreated() } }
        settle()
        storedVat("2026-07-01") shouldNotContain "ASSET_UNDECIDED_GOODS"
    }

    @Test
    fun `a service purchase asks nothing about assets`() {
        laptop()

        storedVat("2026-07-01") shouldNotContain "ASSET_UNDECIDED_GOODS"
    }
}
