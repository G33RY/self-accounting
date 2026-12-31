package hu.gergoimre.selfaccounting.app.asset

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.BeforeEach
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
 * What the owner reads about the changes of an asset and of its invoices: each change a sentence, written wherever the
 * owner made it (the asset page, a purchase line, a sale line, a corrected invoice). Every document here is invented.
 */
class AssetHistoryIT : IntegrationTest() {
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

    private fun purchase(number: String): String {
        invoices.importFromSource(TestInvoices.purchase(number, "2026-07-10", 400_000, 108_000, supplier = "Example Computers Kft"), "test")
        settle()
        return idOfInvoice(number)
    }

    private fun sale(): String {
        invoices.importFromSource(TestInvoices.sale("SALE-0042", "2026-11-12", 150_000, 40_500), "test")
        settle()
        return idOfInvoice("SALE-0042")
    }

    private fun idOfInvoice(number: String): String =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()
            .toString()

    private fun create(invoiceId: String): String {
        val body =
            mockMvc
                .post("/api/v1/assets") {
                    idempotencyKey()
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"invoiceId":"$invoiceId","lineNo":1,"name":"Laptop","kind":"ASSET","inUseFrom":"2026-07"}"""
                }.andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString
        return JsonPath.read(body, "$.id")
    }

    private fun patchAsset(
        id: String,
        body: String,
    ) {
        val version: Int =
            JsonPath.read(
                mockMvc
                    .get("/api/v1/assets/$id")
                    .andReturn()
                    .response.contentAsString,
                "$.version",
            )
        mockMvc
            .patch("/api/v1/assets/$id") {
                ifMatch(ETagSupport.toETag(version))
                contentType = MediaType.APPLICATION_JSON
                content = body
            }.andExpect { status { isOk() } }
        settle()
    }

    /** The owner's asset mark on line 1 of invoice [id], set from the invoice page. */
    private fun mark(
        id: String,
        body: String,
    ) = mockMvc
        .put("/api/v1/invoices/$id/lines/1/asset-mark") {
            ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.also { settle() }

    private fun assetHistory(id: String): String =
        mockMvc
            .get("/api/v1/assets/$id/history")
            .andExpect {
                status { isOk() }
            }.andReturn()
            .response.contentAsString

    private fun invoiceHistory(
        id: String,
        language: String = "en",
    ): String =
        mockMvc
            .get("/api/v1/audit-log") {
                param("size", "200")
                header("Accept-Language", language)
            }.andExpect { status { isOk() } }
            .andReturn()
            .response.contentAsString
            .let { JsonPath.parse(it).read<List<Any>>("$.items[?(@.subjectId == '$id')]") }
            .let { JsonPath.parse(it).jsonString() }

    private fun titles(history: String): List<String> = JsonPath.read(history, "$[*].actionLabel.message")

    private fun details(
        history: String,
        index: Int,
    ): List<String> = JsonPath.read(history, "$[$index].detailLines[*].text.message")

    @Test
    fun `an asset's history words each change as a sentence of its own`() {
        val id = create(purchase("LAP-0077"))
        patchAsset(id, """{"name":"Work laptop"}""")
        patchAsset(id, """{"disposed":true,"disposedOn":"2026-12-20"}""")
        patchAsset(id, """{"disposed":false}""")
        val upgrade = purchase("RAM-0003")
        mockMvc
            .post("/api/v1/assets/$id/lines") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"invoiceId":"$upgrade","lineNo":1}"""
            }.andExpect { status { isOk() } }
        mockMvc.delete("/api/v1/assets/$id/lines/$upgrade/1").andExpect { status { isOk() } }

        val history = assetHistory(id)
        titles(history) shouldBe
            listOf(
                "Invoice line taken off the asset",
                "Invoice line added to the asset",
                "Disposal taken back",
                "Marked as disposed of",
                "Asset details changed",
                "Asset created from an invoice line",
            )
        details(history, 3).single() shouldContain "Disposed of on"
        details(history, 4).single() shouldContain "Name:"
        details(history, 1) shouldContain "Line: 1"
    }

    @Test
    fun `a sale picked on the sale invoice is in the asset's history and the invoice's, and so is taking it back`() {
        val id = create(purchase("LAP-0077"))
        val saleId = sale()

        mark(saleId, """{"soldAssetId":"$id","notAsset":false}""").andExpect {
            status { isOk() }
            jsonPath("$.lines[0].soldAssetId") { value(id) }
        }
        mark(saleId, """{"soldAssetId":null,"notAsset":false}""").andExpect { status { isOk() } }

        titles(assetHistory(id)).take(2) shouldBe listOf("Sale taken off the asset", "Sold by an invoice line")
        val invoiceHistory = invoiceHistory(saleId)
        titles(invoiceHistory).take(2) shouldBe listOf("Line no longer sells an asset", "Line sells an asset")
        details(invoiceHistory, 1) shouldContainExactlyInAnyOrder listOf("Line: 1", "Asset: Laptop")
    }

    @Test
    fun `marking a line not an asset changes nothing else on the invoice and says so in its history`() {
        val id = purchase("CAB-0001")
        val before =
            mockMvc
                .get("/api/v1/invoices/$id")
                .andReturn()
                .response.contentAsString

        mark(id, """{"notAsset":true}""").andExpect {
            status { isOk() }
            jsonPath("$.lines[0].notAsset") { value(true) }
        }

        val after =
            mockMvc
                .get("/api/v1/invoices/$id")
                .andReturn()
                .response.contentAsString
        JsonPath.read<String>(after, "$.classificationStatus") shouldBe JsonPath.read(before, "$.classificationStatus")
        JsonPath.read<Any?>(after, "$.lines[0].treatmentBasis") shouldBe JsonPath.read(before, "$.lines[0].treatmentBasis")
        val history = invoiceHistory(id)
        titles(history).first() shouldBe "Line marked as not an asset"
        titles(history) shouldNotContain "Invoice corrected"
        details(history, 0) shouldBe listOf("Line: 1")
        // The same words as the line's button, „Nem tárgyi eszköz”.
        titles(invoiceHistory(id, "hu")).first() shouldBe "Sor megjelölve: nem tárgyi eszköz"

        mark(id, """{"notAsset":false}""").andExpect { status { isOk() } }
        titles(invoiceHistory(id)).first() shouldBe "“Not an asset” mark taken off a line"
        titles(invoiceHistory(id, "hu")).first() shouldBe "A „nem tárgyi eszköz” jelölés levéve egy sorról"
    }

    @Test
    fun `the invoice's history says which of its lines went into an asset`() {
        val invoiceId = purchase("LAP-0077")
        create(invoiceId)

        val history = invoiceHistory(invoiceId)
        titles(history).first() shouldBe "Line added to an asset"
        details(history, 0) shouldContainExactlyInAnyOrder listOf("Line: 1", "Asset: Laptop")
    }

    @Test
    fun `a correction that drops an asset's line from the invoice says so in the asset's history`() {
        val invoiceId = purchase("LAP-0077")
        val id = create(invoiceId)

        mockMvc
            .patch("/api/v1/invoices/$invoiceId") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$invoiceId"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"description":"Laptop","vatRate":0.27,"netAmount":"400000","vatAmount":"108000",""" +
                    """"grossAmount":"508000","vatTreatment":"DOMESTIC_PURCHASE"}],""" +
                    """"reason":"the owner sets the line as the paper document shows"}"""
            }.andExpect { status { isOk() } }
        settle()

        titles(assetHistory(id)).first() shouldBe "Invoice line taken off the asset"
        titles(invoiceHistory(invoiceId)) shouldContain "Line taken off an asset"
    }

    /** Sets invoice [id]'s lines as the owner would on the invoice page. */
    private fun setLines(
        id: String,
        lines: String,
        status: String? = null,
    ) = mockMvc
        .patch("/api/v1/invoices/$id") {
            ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
            contentType = MediaType.APPLICATION_JSON
            content =
                """{"billingKind":"ONE_OFF","lines":[$lines],${status?.let { "\"status\":\"$it\"," } ?: ""}""" +
                """"reason":"the owner sets the lines as the paper document shows"}"""
        }.andExpect { status { isOk() } }
        .also { settle() }

    private fun purchaseLine(
        description: String,
        extra: String = "",
    ) = """{"description":"$description","vatRate":0.27,"netAmount":"200000","vatAmount":"54000","grossAmount":"254000",""" +
        """"vatTreatment":"DOMESTIC_PURCHASE"$extra}"""

    private fun saleLine(extra: String = "") =
        """{"description":"Used laptop","vatRate":0.27,"netAmount":"150000","vatAmount":"40500","grossAmount":"190500",""" +
            """"vatTreatment":"DOMESTIC_SALE"$extra}"""

    private fun count(where: String): Int = jdbc.sql("select count(*) from audit_log where $where").query(Int::class.java).single()

    private fun invoiceVersion(id: String): Int =
        JsonPath.read(
            mockMvc
                .get("/api/v1/invoices/$id")
                .andReturn()
                .response.contentAsString,
            "$.version",
        )

    // Two lines of one asset on one invoice count as two: dropping one of them is a change, renumbering them is not.
    @Test
    fun `dropping one of two lines of the same asset on one invoice says so, renumbering them does not`() {
        val invoiceId = purchase("LAP-0077")
        setLines(invoiceId, purchaseLine("Laptop") + "," + purchaseLine("Docking station"))
        val id = create(invoiceId)
        mockMvc
            .post("/api/v1/assets/$id/lines") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"invoiceId":"$invoiceId","lineNo":2}"""
            }.andExpect { status { isOk() } }
        settle()
        val before = titles(assetHistory(id)).size

        setLines(invoiceId, purchaseLine("Docking station", ",\"assetId\":\"$id\"") + "," + purchaseLine("Laptop", ",\"assetId\":\"$id\""))
        titles(assetHistory(id)).size shouldBe before

        setLines(invoiceId, purchaseLine("Laptop", ",\"assetId\":\"$id\""))
        titles(assetHistory(id)).first() shouldBe "Invoice line taken off the asset"
        titles(assetHistory(id)).size shouldBe before + 1
        titles(invoiceHistory(invoiceId)) shouldContain "Line taken off an asset"
    }

    // The owner's decision of 2026-12-31: "Keep the asset's name" in the invoice's history once the asset is deleted.
    @Test
    fun `an invoice's history still names an asset deleted since`() {
        val invoiceId = purchase("LAP-0077")
        val id = create(invoiceId)

        mockMvc.delete("/api/v1/assets/$id").andExpect { status { isNoContent() } }
        settle()

        val history = invoiceHistory(invoiceId)
        titles(history).first() shouldBe "Line taken off an asset"
        details(history, 0) shouldContainExactlyInAnyOrder listOf("Line: 1", "Asset: Laptop (no longer exists)")
    }

    // Deleting an asset takes it off a cancelled sale's line too: that line no longer sells it, it was never in it.
    @Test
    fun `deleting an asset a cancelled sale named says the sale line no longer sells it`() {
        val id = create(purchase("LAP-0077"))
        val saleId = sale()
        setLines(saleId, saleLine(",\"soldAssetId\":\"$id\""), status = "CANCELLED")

        mockMvc.delete("/api/v1/assets/$id").andExpect { status { isNoContent() } }
        settle()

        titles(invoiceHistory(saleId)).first() shouldBe "Line no longer sells an asset"
    }

    @Test
    fun `an asset patch that changes nothing writes nothing`() {
        val id = create(purchase("LAP-0077"))

        patchAsset(id, """{"name":"Laptop"}""")

        titles(assetHistory(id)) shouldBe listOf("Asset created from an invoice line")
    }

    @Test
    fun `a line mark is refused on a page opened before, on a line that does not exist and against the rules`() {
        val saleId = sale()
        val stale = mockMvc.currentETag("/api/v1/invoices/$saleId")
        mark(saleId, """{"notAsset":true}""").andExpect { status { isOk() } }

        mockMvc
            .put("/api/v1/invoices/$saleId/lines/1/asset-mark") {
                ifMatch(stale)
                contentType = MediaType.APPLICATION_JSON
                content = """{"notAsset":false}"""
            }.andExpect { status { isConflict() } }
        mockMvc
            .put("/api/v1/invoices/$saleId/lines/9/asset-mark") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$saleId"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"notAsset":true}"""
            }.andExpect { status { isNotFound() } }
        val id = create(purchase("LAP-0077"))
        mark(saleId, """{"soldAssetId":"$id","notAsset":true}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.params.line") { value(1) }
        }
    }

    @Test
    fun `the same line mark twice moves the version on once and writes one entry`() {
        val id = purchase("CAB-0001")
        val version = invoiceVersion(id)

        mark(id, """{"notAsset":true}""").andExpect { status { isOk() } }
        mark(id, """{"notAsset":true}""").andExpect { status { isOk() } }

        invoiceVersion(id) shouldBe version + 1
        count("action = 'INVOICE_LINE_NOT_ASSET' and subject_id = '$id'") shouldBe 1
    }
}
