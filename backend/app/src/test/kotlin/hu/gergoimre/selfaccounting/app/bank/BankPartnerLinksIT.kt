package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import io.kotest.matchers.shouldBe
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
import tools.jackson.databind.JsonNode

/**
 * Which partner a bank row is with (design §4): a card payment names only the merchant, as the
 * card network prints it, and is linked to the partner known by that name; nobody is ever made from
 * a bank row. All names are invented.
 */
class BankPartnerLinksIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    private fun read(url: String): JsonNode =
        json.mapper.readTree(
            mockMvc
                .get(url)
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    private fun partner(
        name: String,
        alias: String? = null,
    ): String {
        val identifiers = alias?.let { """[{"kind":"NAME","value":"$it"}]""" } ?: "[]"
        return mockMvc
            .post("/api/v1/partners") {
                idempotencyKey()
                contentType = MediaType.APPLICATION_JSON
                content = """{"displayName":"$name","kind":"BUSINESS","identifiers":$identifiers}"""
            }.andExpect { status { isCreated() } }
            .andReturn()
            .response.contentAsString
            .let { json.mapper.readTree(it)["id"].asString() }
    }

    private fun decideBusinessExpense(partnerId: String) {
        mockMvc
            .put("/api/v1/partners/$partnerId/decisions") {
                ifMatch(mockMvc.currentETag("/api/v1/partners/$partnerId"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"decisions":{"BANK_CATEGORY":"BUSINESS_EXPENSE"}}"""
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun import(statement: String) {
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "nov.csv", "text/csv", statement.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun rows(): Map<String, JsonNode> {
        val items = read("/api/v1/bank-transactions")["items"]
        return (0 until items.size()).associate { items[it]["description"].asString() to items[it] }
    }

    private fun linkedPartner(row: JsonNode): String? = row["partnerLink"]?.takeUnless { it.isNull }?.get("partnerId")?.asString()

    private fun partners(): Int = count("partner")

    /** The rows as a version before card merchants were read left them: no counterparty, checked for a partner, none found. */
    private fun forgetMerchants() {
        jdbc
            .sql(
                "update bank_transaction set counterparty = null, partner_id = null, partner_link = null, " +
                    "partner_linked_at = null, partner_resolved_at = now(), category = null, classification_status = 'NEEDS_REVIEW' " +
                    "where type = 'CARD_PAYMENT'",
            ).update()
    }

    private fun runBackfill() {
        awaitRun(mockMvc.post("/api/v1/jobs/bank-partner-backfill/run") { idempotencyKey() })
        settle()
    }

    /** What the last linking run says it did, in [language]. */
    private fun backfillResult(language: String = "en"): String {
        val runs =
            mockMvc
                .get("/api/v1/job-runs") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
                .andReturn()
                .response.contentAsString
                .let(json.mapper::readTree)["items"]
        return (0 until runs.size())
            .map { runs[it] }
            .first { it["job"].asString() == "bank-partner-backfill" }["summary"]["message"]
            .asString()
    }

    @Test
    fun `a card payment is linked to the partner whose name or known-as name its merchant starts with`() {
        val host = partner("Examplehost GmbH")
        val electronics = partner("Példa Elektronika Kft", alias = "Exampletronic")
        decideBusinessExpense(host)
        val before = partners()

        import(STATEMENT)

        val rows = rows()
        rows.getValue("Examplehost.com")["counterparty"].asString() shouldBe "Examplehost.com"
        linkedPartner(rows.getValue("Examplehost.com")) shouldBe host
        rows.getValue("Examplehost.com")["partnerLink"]["basis"].asString() shouldBe "NAME"
        rows.getValue("Examplehost.com")["classificationStatus"].asString() shouldBe "CLASSIFIED"
        linkedPartner(rows.getValue("EXAMPLETRONIC BUDAPEST")) shouldBe electronics
        linkedPartner(rows.getValue("Corner Cafe")) shouldBe null
        partners() shouldBe before
    }

    @Test
    fun `a card payment collected by a payment processor is linked to the merchant behind its prefix, not to the processor`() {
        val shop = partner("Exampleshop Kft")
        partner("Example Payments Zrt", alias = "Barion")
        val before = partners()

        import(
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,BARION *EXAMPLESHOP,-8900.00,0.00,HUF,COMPLETED,91100.00
            """.trimIndent(),
        )

        val row = rows().getValue("BARION *EXAMPLESHOP")
        linkedPartner(row) shouldBe shop
        row["partnerLink"]["basis"].asString() shouldBe "NAME"
        partners() shouldBe before
    }

    @Test
    fun `a marketplace charge the owner gave a partner links the next charge, whose order reference differs, to it too`() {
        val marketplace = partner("Example Marketplace Sarl")
        import(
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,AMZN Mktp DE*1A2B3C4D5,-5490.00,0.00,HUF,COMPLETED,94510.00
            """.trimIndent(),
        )
        val first = rows().getValue("AMZN Mktp DE*1A2B3C4D5")
        mockMvc
            .patch("/api/v1/bank-transactions/${first["id"].asString()}") {
                ifMatch(mockMvc.bankTransactionETag(java.util.UUID.fromString(first["id"].asString())))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"BUSINESS_EXPENSE","partnerId":"$marketplace","remember":true}"""
            }.andExpect { status { isOk() } }
        settle()
        val before = partners()

        import(
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            CARD_PAYMENT,Current,2026-11-20 11:00:00,2026-11-20 12:00:00,AMZN Mktp DE*7Z8Y9X0W1,-2990.00,0.00,HUF,COMPLETED,91520.00
            """.trimIndent(),
        )

        val next = rows().getValue("AMZN Mktp DE*7Z8Y9X0W1")
        linkedPartner(next) shouldBe marketplace
        next["partnerLink"]["basis"].asString() shouldBe "NAME"
        partners() shouldBe before
    }

    @Test
    fun `card payments imported without their merchant get it, and their partner, from the linking job`() {
        val host = partner("Examplehost GmbH")
        val electronics = partner("Példa Elektronika Kft", alias = "Exampletronic")
        decideBusinessExpense(host)
        import(STATEMENT)
        forgetMerchants()
        val before = partners()

        runBackfill()

        val rows = rows()
        rows.getValue("Examplehost.com")["counterparty"].asString() shouldBe "Examplehost.com"
        linkedPartner(rows.getValue("Examplehost.com")) shouldBe host
        rows.getValue("Examplehost.com")["classificationStatus"].asString() shouldBe "CLASSIFIED"
        linkedPartner(rows.getValue("EXAMPLETRONIC BUDAPEST")) shouldBe electronics
        linkedPartner(rows.getValue("Corner Cafe")) shouldBe null
        partners() shouldBe before
        backfillResult() shouldBe "Bank transactions checked: 3, linked to a partner: 2."
    }

    @Test
    fun `a card payment of a purchase is linked to the invoice's partner even when its merchant names nobody`() {
        invoices.importFromSource(TestInvoices.purchase("EC-1", "2026-11-04", 10_000, 2_700, supplier = "Example Cloud Kft"), "test")
        settle()
        val invoice = jdbc.sql("select id from invoice where invoice_number = 'EC-1'").query(String::class.java).single()
        val cloud = read("/api/v1/invoices/$invoice")["partner"]["id"].asString()

        import(
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,EXCLD*MONTHLY,-12700.00,0.00,HUF,COMPLETED,87300.00
            """.trimIndent(),
        )

        val row = rows().getValue("EXCLD*MONTHLY")
        linkedPartner(row) shouldBe cloud
        row["partnerLink"]["basis"].asString() shouldBe "INVOICE"
    }

    @Test
    fun `a payment linked to an invoice remembers its category for the invoice's partner, making nobody from the bank's name`() {
        invoices.importFromSource(TestInvoices.sale("EX-31", "2026-11-03", 100_000, 27_000), "test")
        settle()
        val invoice = jdbc.sql("select id from invoice where invoice_number = 'EX-31'").query(String::class.java).single()
        val customer = read("/api/v1/invoices/$invoice")["partner"]["id"].asString()
        import(
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            TOPUP,Current,2026-11-10 10:00:00,2026-11-10 10:00:05,Payment from Example Payer Zrt,127000.00,0.00,HUF,COMPLETED,127000.00
            """.trimIndent(),
        )
        val row = rows().getValue("Payment from Example Payer Zrt")
        val before = partners()

        mockMvc
            .patch("/api/v1/bank-transactions/${row["id"].asString()}") {
                ifMatch(mockMvc.bankTransactionETag(java.util.UUID.fromString(row["id"].asString())))
                contentType = MediaType.APPLICATION_JSON
                content = """{"category":"REVENUE","invoiceId":"$invoice","remember":true}"""
            }.andExpect { status { isOk() } }
        settle()

        linkedPartner(rows().getValue("Payment from Example Payer Zrt")) shouldBe customer
        partners() shouldBe before
        val decisions = read("/api/v1/partners/$customer")["decisions"]
        (0 until decisions.size()).map { decisions[it]["field"].asString() to decisions[it]["value"].asString() } shouldBe
            listOf("BANK_CATEGORY" to "REVENUE")
    }

    @Test
    fun `the linking job tells how many rows it checked apart from how many got a partner`() {
        partner("Example Client Kft")
        import(STATEMENT)
        // As rows imported before partners existed: never checked.
        jdbc.sql("update bank_transaction set partner_id = null, partner_link = null, partner_resolved_at = null").update()

        runBackfill()

        backfillResult("en") shouldBe "Bank transactions checked: 4, linked to a partner: 1."
        backfillResult("hu") shouldBe "Átnézett banki tételek: 4, partnerhez kötve: 1."
    }

    private companion object {
        val STATEMENT =
            """
            Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
            TOPUP,Current,2026-11-02 10:00:00,2026-11-02 10:00:05,Payment from Example Client Kft,100000.00,0.00,HUF,COMPLETED,100000.00
            CARD_PAYMENT,Current,2026-11-05 11:00:00,2026-11-05 12:00:00,Examplehost.com,-4500.00,0.00,HUF,COMPLETED,95500.00
            CARD_PAYMENT,Current,2026-11-06 11:00:00,2026-11-06 12:00:00,EXAMPLETRONIC BUDAPEST,-19990.00,0.00,HUF,COMPLETED,75510.00
            CARD_PAYMENT,Current,2026-11-07 08:00:00,2026-11-07 09:00:00,Corner Cafe,-1200.00,0.00,HUF,COMPLETED,74310.00
            """.trimIndent()
    }
}
