package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.TestInvoices
import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.time.LocalDate
import java.util.UUID

/** A BinX "Tranzakció export" imported into the BinX account. */
class BinxImportIT : BinxIntegrationTest() {
    @Autowired
    lateinit var invoices: InvoiceService

    private fun rows(sql: String): List<String> =
        jdbc
            .sql(sql)
            .query(String::class.java)
            .list()
            .map { it.orEmpty() }

    @Test
    fun `an export with a top-up, a transfer, its fee and a card purchase books each row signed, the fee as a bank fee`() {
        upload(binxExport(listOf(TOP_UP, TRANSFER, FEE, CARD))).andExpect {
            status { isOk() }
            jsonPath("$.status") { value("IMPORTED") }
            jsonPath("$.rowsNew") { value(4) }
        }

        rows(
            "select type || ' ' || amount || ' ' || fee || ' ' || coalesce(counterparty, '-') || ' ' || coalesce(category, '-') " +
                "from bank_transaction order by booked_at, amount",
        ) shouldBe
            listOf(
                "CDPT 200000 0 Example Owner -",
                "DMCT -120000 0 Example Supplier Kft -",
                "CHRG -150 0 - BANK_FEE",
                "CAPA -4990 0 BARION *EXAMPLESHOP -",
            )
        rows("select coalesce(counterparty_account, '-') || ' ' || bank_reference from bank_transaction where type = 'DMCT'") shouldBe
            listOf("00000000-11111111-22222222 TX-0002")
    }

    @Test
    fun `a top-up is the blocking is-this-revenue question until the owner answers it`() {
        upload(binxExport(listOf(TOP_UP)))

        count("question", "kind = 'BANK_CATEGORY' and status = 'OPEN'") shouldBe 1
        rows("select classification_status from bank_transaction") shouldBe listOf("NEEDS_REVIEW")
    }

    @Test
    fun `re-importing an overlapping export adds only the new rows, and the same file twice adds none`() {
        upload(binxExport(listOf(TOP_UP, TRANSFER), end = "2026.10.06")).andExpect { jsonPath("$.rowsNew") { value(2) } }

        val full = binxExport(listOf(TOP_UP, TRANSFER, FEE, CARD))
        upload(full).andExpect {
            jsonPath("$.rowsNew") { value(2) }
            jsonPath("$.rowsDuplicate") { value(2) }
        }
        upload(full, name = "again.csv").andExpect {
            jsonPath("$.rowsNew") { value(0) }
            jsonPath("$.rowsDuplicate") { value(4) }
        }
        count("bank_transaction") shouldBe 4
    }

    @Test
    fun `the export's period is stored on the import and listed with it`() {
        upload(binxExport(listOf(TOP_UP))).andExpect {
            jsonPath("$.periodStart") { value("2026-10-01") }
            jsonPath("$.periodEnd") { value("2026-12-26") }
        }

        mockMvc.get("/api/v1/bank-imports").andExpect {
            jsonPath("$[0].periodStart") { value("2026-10-01") }
            jsonPath("$[0].periodEnd") { value("2026-12-26") }
        }
    }

    @Test
    fun `an export with no rows imports and covers its period`() {
        upload(binxExport(emptyList(), start = "2026.07.01", end = "2026.09.30")).andExpect {
            jsonPath("$.status") { value("IMPORTED") }
            jsonPath("$.rowsNew") { value(0) }
        }

        bankAccounts.statementsUploaded(StatementCadence.QUARTERLY, DateRange(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 9, 30))) shouldBe
            true
        bankAccounts.statementsUploaded(
            StatementCadence.QUARTERLY,
            DateRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)),
        ) shouldBe false
    }

    @Test
    fun `each problem blocks the import, books no row and alerts the owner, naming the line`() {
        val revolut =
            "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance\n" +
                "Transfer,Pro,2026-11-06 14:20:30,2026-11-06 14:20:31,To Example Bt,-12000.00,0.00,HUF,COMPLETED,141400.00\n"
        val cases =
            listOf(
                binxExport(listOf(TOP_UP, "2026.10.06,2026.10.06,T,-500,Valami új,XXXX,Example Kft,,,TX-0009")) to "Line 9",
                binxExport(listOf(TOP_UP)).replace("Közlemény", "Megjegyzés") to "line 7",
                binxExport(listOf(TOP_UP)).replace("Devizanem,", "Pénznem,") to "line 5",
                revolut to "line 1",
                binxExport(listOf(TOP_UP, CARD.replace("2026.10.09", "2027.01.02"))) to "Line 9",
                binxExport(listOf(TRANSFER.replace(",T,-120000,", ",T,120000,"))) to "Line 8",
                binxExport(listOf(TOP_UP)).replace("Devizanem,HUF", "Devizanem,EUR") to "EUR",
                binxExport(listOf(TOP_UP, TOP_UP)) to "Line 9",
            )

        for ((text, named) in cases) {
            truncateAllTables()
            bankAccounts.seed()
            upload(text).andExpect { jsonPath("$.status") { value("BLOCKED") } }

            count("bank_transaction") shouldBe 0
            rows("select details::text from alert where code = 'BANK_IMPORT_BLOCKED' and severity = 'CRITICAL'").single() shouldContain
                named
        }
    }

    @Test
    fun `a BinX transfer pays an inbound invoice of the same amount and partner, the way a Revolut transfer does`() {
        invoices.importFromSource(
            TestInvoices
                .source(
                    direction = InvoiceDirection.INBOUND,
                    number = "INV-2026-001",
                    issue = "2026-10-01",
                    supplier = Triple("Example Supplier Kft", "11111111-2-42", "HU"),
                    customer = Triple("Saját EV", TestInvoices.OWN_TAX_NUMBER, "HU"),
                    customerStatus = CustomerVatStatus.DOMESTIC,
                    amounts = TestInvoices.Amounts(bd("94488"), bd("25512"), rate = bd("27")),
                ).copy(paymentDueDate = LocalDate.parse("2026-10-08")),
            "test",
        )
        val invoice = jdbc.sql("select id from invoice where invoice_number = 'INV-2026-001'").query(UUID::class.java).single()

        upload(binxExport(listOf(TRANSFER, FEE)))
        settle()

        rows("select coalesce(invoice_id::text, '-') || ' ' || category from bank_transaction where type = 'DMCT'") shouldBe
            listOf("$invoice BUSINESS_EXPENSE")
        rows(
            "select coalesce(t.partner_id::text, '-') from bank_transaction t where t.type = 'DMCT' " +
                "and t.partner_id = (select partner_id from invoice where id = '$invoice')",
        ).size shouldBe 1
    }
}
