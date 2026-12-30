package hu.gergoimre.selfaccounting.app.filing.manual

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.Filings
import hu.gergoimre.selfaccounting.app.filing.api.QuarterSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.filing.internal.manual.Form2665
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.hamcrest.Matchers.hasItem
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import java.time.LocalDate
import java.util.UUID

class FilingGuideIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var filings: FilingService

    @Autowired lateinit var repo: Filings

    private val november = LocalDate.parse("2026-11-01")

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    /** November with one 27% domestic sale of 120 000 + 32 400, approved. */
    private fun approvedNovember(): FilingId {
        invoices.importFromSource(TestInvoices.sale("E-2026-11", "2026-11-03", 120_000, 32_400), "test")
        val id = jdbc.sql("select id from invoice where invoice_number = 'E-2026-11'").query(UUID::class.java).single()
        mockMvc
            .patch("/api/v1/invoices/$id") {
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$id"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"lines":[{"vatRate":0.27,"netAmount":120000,"vatAmount":32400,""" +
                    """"grossAmount":152400,"vatTreatment":"DOMESTIC_SALE"}]}"""
            }.andExpect { status { isOk() } }
        val filing = repo.versions(FilingKind.VAT_RETURN, november).first()
        mockMvc
            .post("/api/v1/filings/${filing.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))
            }.andExpect { status { isOk() } }
        return filing.id
    }

    private fun guide(id: FilingId): JsonNode =
        json.mapper.readTree(
            mockMvc
                .get("/api/v1/filings/$id/guide")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    @Test
    fun `a return gets no guide before it is approved`() {
        val draft = repo.versions(FilingKind.VAT_RETURN, november).first()
        draft.state shouldBe FilingState.AWAITING_APPROVAL

        mockMvc.get("/api/v1/filings/${draft.id}/guide").andExpect { status { isConflict() } }
        mockMvc.get("/api/v1/filings/${draft.id}/anyk-xml").andExpect { status { isConflict() } }
    }

    @Test
    fun `the VAT guide lists every row of the approved return with the same value, and what eAFA pre-fills`() {
        val id = approvedNovember()
        val vat = json.mapper.convertValue(filings.get(id).result["vat"], VatResultSnapshot::class.java)

        val rows = guide(id)["sections"].flatMap { it["rows"] }.filter { it["row"].isString }
        // Every cell the return fills is in the guide, with the value the engine computed.
        for (layout in Form2665.ROWS) {
            val row = vat.rows[layout.code] ?: continue
            layout.base?.let { cell ->
                rows.single { it["row"].asString() == layout.code && it["column"].asString() == cell.column }["value"].asString() shouldBe
                    row.base.toPlainString()
            }
            layout.tax?.let { cell ->
                rows.single { it["row"].asString() == layout.code && it["column"].asString() == cell.column }["value"].asString() shouldBe
                    row.tax.toPlainString()
            }
        }
        rows.single { it["row"].asString() == "07" && it["column"].asString() == "c" }.let {
            it["value"].asString() shouldBe "32"
            it["sheet"].asString() shouldBe "2665A-01-01"
            it["prefill"].asString() shouldBe "FROM_ONLINE_SZAMLA"
            it["label"]["message"].asString() shouldBe "Supplies at 27%"
        }
        rows.single { it["row"].asString() == "84" && it["column"].asString() == "c" }["value"].asString() shouldBe "32"

        val guide = guide(id)
        guide["form"].asString() shouldBe "2665"
        guide["xml"]["available"].asBoolean() shouldBe true
        guide["xml"]["url"].asString() shouldBe "/api/v1/filings/$id/anyk-xml"
        guide["xml"]["template"]["version"].asString() shouldBe "2.0"
        // The sale came from NAV, so eÁFA has it.
        guide["invoicesNotInOnlineSzamla"].size() shouldBe 0
    }

    @Test
    fun `the guide is in the owner's requested language`() {
        val id = approvedNovember()
        val body =
            mockMvc
                .get("/api/v1/filings/$id/guide") { header("Accept-Language", "hu") }
                .andReturn()
                .response.contentAsString

        body shouldContain "27%-os kulcs alá tartozó értékesítés"
    }

    @Test
    fun `the ANYK XML carries the approved values under NAV's field ids`() {
        val id = approvedNovember()

        val response =
            mockMvc
                .get("/api/v1/filings/$id/anyk-xml")
                .andExpect {
                    status { isOk() }
                    header { string("Content-Disposition", "attachment; filename=\"2665A-2026-11-01-v2.xml\"") }
                }.andReturn()
                .response
        val xml = response.contentAsString

        xml shouldContain "<nyomtatvanyazonosito>2665A</nyomtatvanyazonosito>"
        xml shouldContain "<adoszam>12345676142</adoszam>"
        xml shouldContain "<tol>20261101</tol>"
        xml shouldContain """<mezo eazon="0B0001C0007BA">120</mezo>"""
        xml shouldContain """<mezo eazon="0B0001C0007CA">32</mezo>"""
        xml shouldContain """<mezo eazon="0D0001D0084CA">32</mezo>"""
        xml shouldContain """<mezo eazon="0A0001F006A">H</mezo>"""
    }

    @Test
    fun `marking submitted needs the receipt number, and keeps the receipt PDF as a document`() {
        val id = approvedNovember()

        mockMvc
            .post("/api/v1/filings/$id/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/$id"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"submissionRef":"  "}"""
            }.andExpect { status { isBadRequest() } }
        filings.get(id).state shouldBe FilingState.APPROVED

        mockMvc
            .multipart("/api/v1/filings/$id/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/$id"))
                file(MockMultipartFile("submissionRef", "", "text/plain", "2612345678".toByteArray()))
                file(MockMultipartFile("receipt", "igazolas.pdf", "application/pdf", TestMails.PDF))
            }.andExpect {
                status { isOk() }
                jsonPath("$.state") { value("SUBMITTED") }
                jsonPath("$.submissionRef") { value("2612345678") }
            }

        val filing = filings.get(id)
        val receipt =
            jdbc
                .sql(
                    "select status || '|' || storage_key from document where id = :id",
                ).param("id", filing.receiptDocumentId!!.value)
                .query(String::class.java)
                .single()
        receipt shouldStartWith "FILING|filing-receipts/"
        count("audit_log", "action = 'FILING_SUBMITTED' and details->>'submissionRef' = '2612345678'") shouldBe 1
    }

    @Test
    fun `the receipt of a return filed by hand is that return's document, not an incoming file`() {
        val id = approvedNovember()
        mockMvc
            .multipart("/api/v1/filings/$id/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/$id"))
                file(MockMultipartFile("submissionRef", "", "text/plain", "2612345678".toByteArray()))
                file(MockMultipartFile("receipt", "igazolas.pdf", "application/pdf", TestMails.PDF))
            }.andExpect { status { isOk() } }
        val receipt =
            filings
                .get(id)
                .receiptDocumentId!!
                .value
                .toString()

        mockMvc.get("/api/v1/documents/$receipt").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("FILING") }
            jsonPath("$.filingId") { value(id.toString()) }
            jsonPath("$.filingRole") { value("HAND_FILING_RECEIPT") }
            jsonPath("$.invoiceId") { doesNotExist() }
        }
        mockMvc.get("/api/v1/documents").andExpect {
            status { isOk() }
            jsonPath("$.items[*].id") { value(not(hasItem(receipt))) }
        }
    }

    @Test
    fun `a receipt that is not a PDF is refused and the return stays approved`() {
        val id = approvedNovember()

        mockMvc
            .multipart("/api/v1/filings/$id/mark-submitted") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/$id"))
                file(MockMultipartFile("submissionRef", "", "text/plain", "2612345678".toByteArray()))
                file(MockMultipartFile("receipt", "igazolas.txt", "text/plain", "not a pdf".toByteArray()))
            }.andExpect { status { isBadRequest() } }

        filings.get(id).state shouldBe FilingState.APPROVED
    }

    @Test
    fun `the contributions guide shows the approved quarter's amounts on the month sheets`() {
        val q3 = repo.versions(FilingKind.CONTRIBUTIONS_2658, LocalDate.parse("2026-07-01")).first()
        mockMvc
            .post("/api/v1/filings/${q3.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${q3.id}"))
            }.andExpect { status { isOk() } }

        val guide = guide(q3.id)

        guide["form"].asString() shouldBe "2658"
        guide["xml"]["available"].asBoolean() shouldBe false
        val months = guide["sections"].filter { it["title"]["key"].asString() == "guide.2658.month" }
        months.size shouldBe 3
        val stored =
            json.mapper.convertValue(
                filings.get(q3.id).result["quarter"],
                QuarterSnapshot::class.java,
            )
        months.zip(stored.months).forEach { (section, month) ->
            section["rows"].single { it["row"].isString && it["row"].asString() == "38" }["value"].asString() shouldBe
                month.socialSecurity.toPlainString()
            section["rows"].single { it["row"].isString && it["row"].asString() == "5" }["value"].asString() shouldBe
                month.socialContributionTax.toPlainString()
        }
    }
}
