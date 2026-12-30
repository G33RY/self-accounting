package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.bank.internal.BankAccountsConfig
import hu.gergoimre.selfaccounting.app.bank.internal.BankAccountsConfigException
import hu.gergoimre.selfaccounting.app.bank.internal.ConfiguredBankAccount
import hu.gergoimre.selfaccounting.app.bank.internal.StoredBankAccount
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path

/** The deployment's bank account list (BANK_ACCOUNTS_FILE) and every way it is refused; all values are made up. */
class BankAccountsConfigTest {
    private val json = Json(JsonMapper.builder().build())
    private val dir: Path = Files.createTempDirectory("bank-accounts")

    /** A made-up account number that no refusal may print. */
    private val iban = "HU00 1111 2222 3333 4444 5555 6666"

    private val revolut =
        """{ "code": "revolut-pro-huf", "bank": "Revolut", "name": "Revolut Pro (HUF)", "currency": "HUF", "statements": "MONTHLY" }"""
    private val binx =
        """{ "code": "binx-huf", "bank": "BinX", "name": "BinX e-pénz", "currency": "HUF", "iban": "$iban", "statements": "QUARTERLY" }"""

    private fun file(text: String): Path = Files.createTempFile(dir, "bank-accounts", ".json").also { Files.writeString(it, text) }

    private fun config(file: Path?) =
        BankAccountsConfig(
            AppProperties(
                bankAccountsFile = file?.toString().orEmpty(),
                bankAccounts =
                    listOf(
                        AppProperties.BankAccountSeed("revolut-pro-huf", "Revolut", "Revolut Pro (HUF)", "HUF", "", "MONTHLY"),
                    ),
            ),
            json,
        )

    private fun accounts(vararg entries: String) = file("""{ "accounts": [ ${entries.joinToString(", ")} ] }""")

    /** The refusal of [file]; it names the file and never the made-up account number. */
    private fun refusal(
        file: Path,
        stored: List<StoredBankAccount> = emptyList(),
    ): String {
        val message =
            shouldThrow<BankAccountsConfigException> {
                config(file).let { it.checkAgainstStored(it.accounts(), stored) }
            }.message!!
        message shouldContain file.toString()
        message shouldNotContain iban
        message shouldNotContain iban.filter(Char::isDigit)
        return message
    }

    @Test
    fun `the file lists the accounts with their bank, currency and statement cadence`() {
        config(accounts(revolut, binx)).accounts() shouldBe
            listOf(
                ConfiguredBankAccount("revolut-pro-huf", "Revolut", "Revolut Pro (HUF)", "HUF", null, StatementCadence.MONTHLY),
                ConfiguredBankAccount("binx-huf", "BinX", "BinX e-pénz", "HUF", iban, StatementCadence.QUARTERLY),
            )
    }

    @Test
    fun `without the file, the built-in Revolut account is the list, with monthly statements`() {
        config(null).accounts() shouldBe
            listOf(ConfiguredBankAccount("revolut-pro-huf", "Revolut", "Revolut Pro (HUF)", "HUF", null, StatementCadence.MONTHLY))
    }

    @Test
    fun `the example file in the repository is a valid list`() {
        config(Path.of("../../deploy/bank-accounts.example.json")).accounts().map { it.code } shouldBe listOf("revolut-pro-huf", "binx-huf")
    }

    @Test
    fun `a file that is missing or not JSON stops the start`() {
        val missing = dir.resolve("absent.json")
        shouldThrow<BankAccountsConfigException> { config(missing).accounts() }.message!! shouldContain missing.toString()
        refusal(file("{ accounts: ")) shouldContain "not JSON"
        refusal(file("""{ "accounts": {} }""")) shouldContain "accounts"
    }

    @Test
    fun `an empty list stops the start`() {
        refusal(accounts()) shouldContain "no account"
    }

    @Test
    fun `a blank, duplicated or malformed code stops the start, naming the field`() {
        refusal(accounts(binx.replace("\"binx-huf\"", "\"\""))) shouldContain "code"
        refusal(accounts(binx.replace("\"binx-huf\"", "\"BinX HUF\""))) shouldContain "code"
        refusal(accounts(binx, binx.replace("BinX e-pénz", "Other name"))) shouldContain "'binx-huf': code"
    }

    @Test
    fun `a blank or duplicated name stops the start`() {
        refusal(accounts(binx.replace("BinX e-pénz", " "))) shouldContain "'binx-huf': name"
        refusal(accounts(revolut, binx.replace("BinX e-pénz", "Revolut Pro (HUF)"))) shouldContain "'binx-huf': name"
    }

    @Test
    fun `a bank other than Revolut or BinX stops the start`() {
        refusal(accounts(binx.replace("\"BinX\"", "\"binx\""))) shouldContain "'binx-huf': bank"
        refusal(accounts(binx.replace("\"BinX\"", "\"OTP\""))) shouldContain "'binx-huf': bank"
    }

    @Test
    fun `a currency that is not an ISO code, or a BinX account in another currency than HUF, stops the start`() {
        refusal(accounts(revolut.replace("\"HUF\"", "\"FORINT\""))) shouldContain "'revolut-pro-huf': currency"
        refusal(accounts(binx.replace("\"HUF\"", "\"EUR\""))) shouldContain "'binx-huf': currency"
    }

    @Test
    fun `a missing or unknown statement cadence stops the start`() {
        refusal(accounts(binx.replace(""", "statements": "QUARTERLY"""", ""))) shouldContain "'binx-huf': statements"
        refusal(accounts(binx.replace("QUARTERLY", "YEARLY"))) shouldContain "'binx-huf': statements"
    }

    @Test
    fun `an account with imports that the list leaves out, or whose bank or currency it changes, stops the start`() {
        val stored = StoredBankAccount("revolut-pro-huf", "Revolut", "HUF", hasImports = true)

        refusal(accounts(binx), listOf(stored)) shouldContain "'revolut-pro-huf'"
        refusal(accounts(revolut.replace("\"Revolut\"", "\"BinX\""), binx), listOf(stored)) shouldContain "'revolut-pro-huf': bank"
        refusal(accounts(revolut.replace("\"HUF\"", "\"EUR\""), binx), listOf(stored)) shouldContain "'revolut-pro-huf': currency"
    }

    @Test
    fun `an account without imports may leave the list or change its bank`() {
        val stored = StoredBankAccount("revolut-pro-huf", "Revolut", "HUF", hasImports = false)

        config(accounts(binx)).let { it.checkAgainstStored(it.accounts(), listOf(stored)) }
    }
}
