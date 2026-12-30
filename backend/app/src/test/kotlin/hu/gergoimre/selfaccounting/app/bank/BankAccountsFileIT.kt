package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.bank.internal.BankAccountRepository
import hu.gergoimre.selfaccounting.app.bank.internal.ConfiguredBankAccount
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.util.UUID

/** The bank accounts set at deployment (BANK_ACCOUNTS_FILE). */
class BankAccountsFileIT : BinxIntegrationTest() {
    @Autowired
    lateinit var accountRows: BankAccountRepository

    private val revolutCsv =
        """
        Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance
        TOPUP,Current,2026-11-02 10:00:00,2026-11-02 10:00:05,Payment from Example Client Kft,127000.00,0.00,HUF,COMPLETED,127000.00
        """.trimIndent()

    @Test
    fun `make sure its configurable at least on hte deployment config - the file's accounts are the bank accounts`() {
        mockMvc.get("/api/v1/bank-accounts").andExpect {
            status { isOk() }
            jsonPath("$.length()") { value(2) }
            jsonPath("$[0].code") { value("revolut-pro-huf") }
            jsonPath("$[0].bank") { value("Revolut") }
            jsonPath("$[0].name") { value("Revolut Pro (HUF)") }
            jsonPath("$[0].currency") { value("HUF") }
            jsonPath("$[0].statements") { value("MONTHLY") }
            jsonPath("$[1].code") { value("binx-huf") }
            jsonPath("$[1].bank") { value("BinX") }
            jsonPath("$[1].name") { value("BinX e-pénz") }
            jsonPath("$[1].currency") { value("HUF") }
            jsonPath("$[1].statements") { value("QUARTERLY") }
        }
    }

    @Test
    fun `the Revolut account seeded before the file keeps its id, imports and transactions, and still imports`() {
        truncateAllTables()
        // What production has before the file: the built-in account (application.yaml), with a statement imported.
        accountRows.upsert(ConfiguredBankAccount("revolut-pro-huf", "Revolut", "Revolut Pro (HUF)", "HUF", null, StatementCadence.MONTHLY))
        val before = accountId(REVOLUT)
        upload(revolutCsv, REVOLUT, "nov.csv").andExpect { jsonPath("$.status") { value("IMPORTED") } }

        bankAccounts.seed()

        accountId(REVOLUT) shouldBe before
        bankAccounts.list().map { it.code } shouldBe listOf(REVOLUT, BINX)
        count("bank_import", "bank_account_id = '${UUID.fromString(before)}'") shouldBe 1
        count("bank_transaction", "bank_account_id = '${UUID.fromString(before)}'") shouldBe 1
        upload(revolutCsv.replace("2026-11-02", "2026-12-02"), REVOLUT, "dec.csv").andExpect {
            jsonPath("$.status") { value("IMPORTED") }
            jsonPath("$.rowsNew") { value(1) }
        }
    }

    @Test
    fun `an account the file no longer lists is removed while it has no imports`() {
        accountRows.upsert(ConfiguredBankAccount("old-huf", "Revolut", "Old account", "HUF", null, StatementCadence.MONTHLY))

        bankAccounts.seed()

        bankAccounts.list().map { it.code } shouldBe listOf(REVOLUT, BINX)
    }
}
