package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.TestInvoices.modifying
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.reconcile.internal.ReconciliationService
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.put
import java.time.LocalDate
import java.util.UUID

/**
 * "this is a storno invoice. it dont look likje it can handle it." — a storno that cancels its
 * original outright leaves nothing to pay, and the supplier's refund of a paid purchase is the
 * storno's payment, never revenue. Invented suppliers, customers and numbers.
 */
class StornoPaymentsIT : IntegrationTest() {
    @Autowired lateinit var invoices: InvoiceService

    @Autowired lateinit var inputs: FilingInputs

    @Autowired lateinit var profiles: ProfileService

    @Autowired lateinit var reconciliation: ReconciliationService

    @Autowired lateinit var bankTransactions: BankTransactionService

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
    ) = TestInvoices.purchase(number, delivery, 100_000, 27_000, supplier = "Example Supplier Kft", supplierTaxNumber = "11111111-2-42")

    /** A storno of [original] issued on [issue], its every amount reversed, its delivery date the original's. */
    private fun storno(
        original: SourceInvoice,
        number: String,
        issue: String,
    ): SourceInvoice =
        TestInvoices
            .purchase(
                number,
                original.deliveryDate.toString(),
                -original.netAmount.toLong(),
                -original.vatAmount.toLong(),
                supplier = original.supplierName!!,
                supplierTaxNumber = original.supplierTaxNumber!!,
            ).copy(issueDate = LocalDate.parse(issue))
            .modifying(NavOperation.STORNO, original.invoiceNumber, 1)

    private fun import(vararg sources: SourceInvoice) {
        sources.forEach { invoices.importFromSource(it, "test") }
        settle()
    }

    private fun bank(vararg rows: String) {
        val csv =
            (
                listOf(
                    "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance",
                ) + rows
            ).joinToString("\n")
        mockMvc
            .multipart("/api/v1/bank-imports") {
                idempotencyKey()
                file(MockMultipartFile("file", "statement.csv", "text/csv", csv.toByteArray()))
                param("accountId", firstBankAccount())
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun id(number: String): UUID =
        jdbc
            .sql("select id from invoice where invoice_number = :n")
            .param("n", number)
            .query(UUID::class.java)
            .single()

    private fun unpaid(): List<String> {
        val body =
            mockMvc
                .get("/api/v1/invoices") { param("unpaid", "true") }
                .andReturn()
                .response.contentAsString
        return json.mapper
            .readTree(body)["items"]
            .toList()
            .map { it["invoiceNumber"].asString() }
    }

    @Test
    fun `acceptance 18 - an unpaid purchase and its storno are not in the unpaid list`() {
        val original = purchase("SZ-2026-0181", "2026-03-05")
        import(original, storno(original, "SZ-2026-0181-S", "2026-03-20"))

        unpaid() shouldNotContain "SZ-2026-0181"
        unpaid() shouldNotContain "SZ-2026-0181-S"
    }

    @Test
    fun `acceptance 18 - the supplier's refund of a paid purchase is the storno's payment, not revenue, and does not pay the original`() {
        val original = purchase("SZ-2026-0182", "2026-03-05")
        import(original, storno(original, "SZ-2026-0182-S", "2026-03-20"))
        bank(
            "TRANSFER,Current,2026-03-06 10:00:00,2026-03-06 10:00:05,To Example Supplier Kft,-127000.00,0.00,HUF,COMPLETED,873000.00",
            "TRANSFER,Current,2026-03-25 10:00:00,2026-03-25 10:00:05," +
                "Refund from Example Supplier Kft,127000.00,0.00,HUF,COMPLETED,1000000.00",
        )

        val refund = row("Refund from Example Supplier Kft")
        refund.first shouldBe id("SZ-2026-0182-S")
        refund.second shouldBe "BUSINESS_EXPENSE"
        // Linking again (every refresh of the returns does) keeps the refund on the storno.
        bankTransactions.linkInvoicePayments()
        row("Refund from Example Supplier Kft").first shouldBe id("SZ-2026-0182-S")
        row("To Example Supplier Kft").first shouldBe id("SZ-2026-0182")
        val profile = profiles.current()!!.profile
        inputs
            .revenue(profile, LocalDate.parse("2026-01-01"), LocalDate.parse("2026-03-31"))
            .items
            .size shouldBe 0
        unpaid() shouldNotContain "SZ-2026-0182"
        unpaid() shouldNotContain "SZ-2026-0182-S"
    }

    @Test
    fun `acceptance 18 - a sale cancelled by its storno is not an unpaid receivable in the reconciliation`() {
        val sale = TestInvoices.sale("E-2026-0183", "2026-09-10", 50_000, 13_500)
        val reversal =
            TestInvoices
                .sale("E-2026-0183-S", "2026-09-10", -50_000, -13_500)
                .copy(issueDate = LocalDate.parse("2026-09-25"))
                .modifying(NavOperation.STORNO, "E-2026-0183", 1)
        import(sale, reversal)

        val outbound = reconciliation.run().single { it.id == "OUTBOUND_INVOICES_PAID" }

        outbound.details.joinToString { it.english } shouldNotContain "E-2026-0183"
        unpaid() shouldNotContain "E-2026-0183"
    }

    /** The invoice a bank row pays, and its category. */
    private fun row(description: String): Pair<UUID?, String?> =
        jdbc
            .sql("select invoice_id, category from bank_transaction where description = :d")
            .param("d", description)
            .query { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getString(2) }
            .single()
}
