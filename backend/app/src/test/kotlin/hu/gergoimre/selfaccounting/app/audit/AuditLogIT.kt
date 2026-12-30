package hu.gergoimre.selfaccounting.app.audit

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.intake.TestMails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.math.BigDecimal
import java.util.UUID

/** Settings › Log: each entry says what happened to what in the owner's words, never with codes, ids or JSON. */
class AuditLogIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var audit: AuditLog

    private val statement =
        """
        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
        CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,To Paper Shop,-4500.00,0.00,HUF,COMPLETED,95500.00
        """.trimIndent()

    @BeforeEach
    fun history() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()

        invoices.importFromSource(TestInvoices.sale("SALE-2026-014", "2026-11-03", 120_000, 32_400), "system")
        val invoiceId = jdbc.sql("select id from invoice").query(UUID::class.java).single()
        mockMvc
            .post("/api/v1/invoices/$invoiceId/confirm") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/invoices/$invoiceId"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"override":false}"""
            }.andExpect { status { isOk() } }

        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "november.csv", "text/csv", statement.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        val rowId = jdbc.sql("select id from bank_transaction").query(UUID::class.java).single()
        val version = jdbc.sql("select version from bank_transaction").query(Int::class.java).single()
        mockMvc
            .patch("/api/v1/bank-transactions/$rowId") {
                ifMatch("\"$version\"")
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"BUSINESS_EXPENSE","remember":false}"""
            }.andExpect { status { isOk() } }
    }

    private fun log(language: String): String =
        mockMvc
            .get("/api/v1/audit-log") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
            .andExpect { status { isOk() } }
            .andReturn()
            .response
            .getContentAsString(Charsets.UTF_8)

    private fun entry(
        body: String,
        action: String,
    ): Map<*, *> = JsonPath.read<List<Map<*, *>>>(body, "$.items[?(@.action == '$action')]").first()

    private fun message(
        entry: Map<*, *>,
        field: String,
    ): String? = (entry[field] as Map<*, *>?)?.get("message") as String?

    private fun details(entry: Map<*, *>): List<String> =
        (entry["detailLines"] as List<*>).map { ((it as Map<*, *>)["text"] as Map<*, *>)["message"] as String }

    private fun links(entry: Map<*, *>): List<Any?> = (entry["detailLines"] as List<*>).map { (it as Map<*, *>)["link"] }

    @Test
    fun `an invoice's entry names the action and the invoice by its number and partner`() {
        val confirmed = entry(log("en"), "INVOICE_CONFIRM")

        message(confirmed, "actionLabel") shouldBe "Invoice confirmed"
        message(confirmed, "subjectLabel") shouldBe "Invoice SALE-2026-014, Ügyfél Kft"
        details(confirmed) shouldContain "Via: the web"

        val hungarian = entry(log("hu"), "INVOICE_CONFIRM")
        message(hungarian, "actionLabel") shouldBe "Számla jóváhagyva"
        message(hungarian, "subjectLabel") shouldBe "SALE-2026-014 számla, Ügyfél Kft"
    }

    @Test
    fun `a storno's entry names its original invoice by number and partner, links it, and never shows its id`() {
        val original = jdbc.sql("select id from invoice").query(UUID::class.java).single()
        audit.record(
            Actor.SYSTEM,
            AuditAction.STORNO_AUTO_CONFIRMED,
            "invoice",
            InvoiceId(original),
            mapOf("originalId" to original, "originalNumber" to "SALE-2026-014"),
        )

        val english = entry(log("en"), "STORNO_AUTO_CONFIRMED")
        details(english) shouldBe listOf("Original invoice: Invoice SALE-2026-014, Ügyfél Kft")
        links(english) shouldBe listOf(mapOf("type" to "invoice", "id" to original.toString()))
        details(english).single() shouldNotContain original.toString()

        details(entry(log("hu"), "STORNO_AUTO_CONFIRMED")) shouldBe listOf("Eredeti számla: SALE-2026-014 számla, Ügyfél Kft")
    }

    @Test
    fun `a detail naming an invoice or a bank row shows its name once, not after its kind again`() {
        val invoice = jdbc.sql("select id from invoice").query(UUID::class.java).single()
        val row = jdbc.sql("select id from bank_transaction").query(UUID::class.java).single()
        audit.record(
            Actor.SYSTEM,
            AuditAction.STORNO_AUTO_CONFIRMED,
            "invoice",
            InvoiceId(invoice),
            mapOf("invoiceId" to invoice, "bankTransactionId" to row),
        )

        details(entry(log("en"), "STORNO_AUTO_CONFIRMED")) shouldBe
            listOf("Invoice SALE-2026-014, Ügyfél Kft", "Bank transaction of 2026-11-05: \u2212HUF\u00A04,500, Paper Shop")
        details(entry(log("hu"), "STORNO_AUTO_CONFIRMED")).first() shouldBe "SALE-2026-014 számla, Ügyfél Kft"
    }

    @Test
    fun `a bank row's entry names the row by its date, amount and party, and its details in words`() {
        val patched = entry(log("en"), "BANK_TRANSACTION_PATCH")

        message(patched, "actionLabel") shouldBe "Bank transaction categorised"
        message(patched, "subjectLabel") shouldBe "Bank transaction of 2026-11-05: \u2212HUF\u00A04,500, Paper Shop"
        details(patched) shouldContain "Category: Business expense"
    }

    @Test
    fun `a change to what an invoice bills names the fields and values in words`() {
        invoices.importFromSource(
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = "INV-0042",
                    issue = "2026-11-25",
                    supplier = Triple("Example Cloud Ltd", null, "IE"),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(BigDecimal("40"), BigDecimal.ZERO, rate = null, currency = "EUR"),
                ).copy(supplierEuVatNumber = "IE1234567X"),
            "test",
        )
        val id = jdbc.sql("select id from invoice where invoice_number = 'INV-0042'").query(UUID::class.java).single()
        val url = "/api/v1/invoices/$id"
        mockMvc
            .patch(url) {
                ifMatch(mockMvc.currentETag(url))
                contentType = MediaType.APPLICATION_JSON
                content = """{"billingKind":"PERIODIC","billingPeriodStart":"2026-10-01","billingPeriodEnd":"2026-10-31"}"""
            }.andExpect { status { isOk() } }

        details(entry(log("en"), "INVOICE_PATCH")) shouldContainAll
            listOf(
                "what it bills: – → A period",
                "billed period from: – → 2026-10-01",
                "billed period to: – → 2026-10-31",
            )
        details(entry(log("hu"), "INVOICE_PATCH")) shouldContain "mit számláz: – → Időszakos"
    }

    @Test
    fun `a correction that changes nothing adds no empty Invoice corrected entry`() {
        invoices.importFromSource(TestInvoices.sale("SALE-2026-015", "2026-11-04", 50_000, 13_500), "system")
        val id = jdbc.sql("select id from invoice where invoice_number = 'SALE-2026-015'").query(UUID::class.java).single()
        val url = "/api/v1/invoices/$id"
        repeat(2) {
            mockMvc
                .patch(url) {
                    ifMatch(mockMvc.currentETag(url))
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"billingKind":"ONE_OFF"}"""
                }.andExpect { status { isOk() } }
        }

        val corrected =
            JsonPath.read<List<Map<*, *>>>(log("en"), "$.items").filter {
                it["action"] == "INVOICE_PATCH" &&
                    it["subjectId"] == id.toString()
            }
        corrected.map(::details) shouldBe listOf(listOf("what it bills: – → One supply"))
    }

    /** The owner's words: "classified by hand (owner@localhost)"; the owner is "you", never their sign-in email. */
    @Test
    fun `the owner's own actions name the owner as you, never by their sign-in, in either language`() {
        message(entry(log("en"), "INVOICE_CONFIRM"), "actorLabel") shouldBe "You"
        message(entry(log("hu"), "INVOICE_CONFIRM"), "actorLabel") shouldBe "Te"
    }

    @Test
    fun `no entry shows an id, a code or JSON, in either language`() {
        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val code = Regex("\\b[A-Z]+(_[A-Z]+)+\\b")
        for (language in listOf("en", "hu")) {
            val items = JsonPath.read<List<Map<*, *>>>(log(language), "$.items")
            items.map { it["action"] } shouldContain "PROFILE_SAVE"
            val shown =
                items.flatMap { e ->
                    listOfNotNull(message(e, "actorLabel"), message(e, "actionLabel"), message(e, "subjectLabel")) + details(e)
                }
            shown.filter { uuid.containsMatchIn(it) || code.containsMatchIn(it) || '{' in it }.shouldBeEmpty()
        }
    }

    /** The owner's words: one History reason showed in English on the Hungarian screen. */
    @Test
    fun `a hand-made draft's reason reads in the reader's language, also on an entry written before`() {
        mockMvc
            .multipart("/api/v1/documents") {
                idempotencyKey()
                file(MockMultipartFile("files", "scan.pdf", "application/pdf", TestMails.PDF))
            }.andExpect { status { isOk() } }
        val documentId = DocumentId(jdbc.sql("select id from document").query(UUID::class.java).single())
        val draft =
            invoices.createManualDraft(
                documentId,
                InvoiceSourceKind.UPLOAD,
                Catalog.text("manualDraft.extractionFailed", "attempts" to 3),
                Actor.SYSTEM,
            )
        // As entries were written before: the reason's English words.
        audit.record(Actor.SYSTEM, AuditAction.INVOICE_MANUAL_DRAFT, "invoice", draft, mapOf("reason" to "reading it failed 3 times"))
        audit.record(
            Actor.SYSTEM,
            AuditAction.INVOICE_MANUAL_DRAFT,
            "invoice",
            draft,
            mapOf("reason" to "PDF reading is not set up: the Anthropic API key is missing"),
        )

        val hungarian =
            JsonPath.read<List<Map<*, *>>>(log("hu"), "$.items[?(@.action == 'INVOICE_MANUAL_DRAFT')]").map { reasonLine(it) }
        hungarian shouldContainAll
            listOf(
                "Indok: a kiolvasás 3 próbálkozás után sem sikerült",
                "Indok: a PDF-kiolvasás nincs beállítva: hiányzik az Anthropic API-kulcs",
            )
        hungarian.count { it == "Indok: a kiolvasás 3 próbálkozás után sem sikerült" } shouldBe 2
        JsonPath.read<List<Map<*, *>>>(log("en"), "$.items[?(@.action == 'INVOICE_MANUAL_DRAFT')]").map { reasonLine(it) } shouldContain
            "Reason: reading it failed 3 times"
    }

    /** The line that shows the stored `reason` detail. */
    private fun reasonLine(entry: Map<*, *>): String =
        (entry["detailLines"] as List<*>)
            .map { it as Map<*, *> }
            .single { it["detail"] == "reason" }
            .let { (it["text"] as Map<*, *>)["message"] as String }
}
