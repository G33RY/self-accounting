package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.core.bank.BankFormat
import hu.gergoimre.selfaccounting.core.bank.BinxCsv
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** A bank account as the deployment configures it, checked by [BankAccountsConfig]. */
data class ConfiguredBankAccount(
    val code: String,
    val bank: String,
    val name: String,
    val currency: String,
    val iban: String?,
    val statements: StatementCadence,
)

/** A stored `bank_account` row as far as the configuration may change it. */
data class StoredBankAccount(
    val code: String,
    val bank: String,
    val currency: String,
    val hasImports: Boolean,
)

/** The configured account list cannot be used; the message names the source, the account and the field, never an account number. */
class BankAccountsConfigException(
    message: String,
) : IllegalStateException(message)

/**
 * The one owner of the bank account list: BANK_ACCOUNTS_FILE (`app.bank-accounts-file`) when set,
 * else the built-in `app.bank-accounts`. Both are checked by the same rules; the app and the deploy's
 * migrate run refuse to start on a list that breaks one, so a bad file stops an update before the
 * release switches.
 */
@Component
class BankAccountsConfig(
    private val props: AppProperties,
    private val json: Json,
) {
    private val file: String get() = props.bankAccountsFile.trim()

    /** Where the list comes from, as the refusals name it. */
    private val source: String get() = if (file.isEmpty()) "app.bank-accounts (application.yaml)" else "BANK_ACCOUNTS_FILE $file"

    /** The configured accounts, checked. */
    fun accounts(): List<ConfiguredBankAccount> {
        val entries =
            if (file.isEmpty()) {
                props.bankAccounts.map { Entry(it.code, it.bank, it.name, it.currency, it.iban, it.statements) }
            } else {
                read(Path.of(file))
            }
        val problems = mutableListOf<String>()
        if (entries.isEmpty()) problems += "lists no account"
        val accounts = entries.mapIndexedNotNull { index, entry -> check(index, entry, problems) }
        duplicates(accounts, ConfiguredBankAccount::code, "code", problems)
        duplicates(accounts, { it.name.trim() }, "name", problems)
        refuseIfAny(problems)
        return accounts
    }

    /**
     * Refuses a list the stored accounts cannot follow: an account with imports must stay, at the same
     * bank and in the same currency, or its statements and rows would belong to an account that no
     * longer exists or reads differently.
     */
    fun checkAgainstStored(
        configured: List<ConfiguredBankAccount>,
        stored: List<StoredBankAccount>,
    ) {
        val byCode = configured.associateBy { it.code }
        val problems =
            stored.filter { it.hasImports }.flatMap { account ->
                val listed = byCode[account.code]
                when {
                    listed == null -> {
                        listOf("account '${account.code}' has imported statements, so it cannot leave the list")
                    }

                    else -> {
                        listOfNotNull(
                            "account '${account.code}': bank cannot change, it has imported statements".takeIf {
                                listed.bank != account.bank
                            },
                            "account '${account.code}': currency cannot change, it has imported statements"
                                .takeIf { listed.currency != account.currency },
                        )
                    }
                }
            }
        refuseIfAny(problems)
    }

    private fun refuseIfAny(problems: List<String>) {
        if (problems.isNotEmpty()) throw BankAccountsConfigException("$source: ${problems.joinToString("; ")}")
    }

    private fun read(path: Path): List<Entry> {
        val accounts = parse(path)?.get("accounts")
        if (accounts == null || !accounts.isArray) {
            throw BankAccountsConfigException("$source: \"accounts\" must be a list (deploy/bank-accounts.example.json)")
        }
        return (0 until accounts.size()).map { i -> entry(accounts.get(i)) }
    }

    private fun parse(path: Path): JsonNode? =
        try {
            json.mapper.readTree(Files.readString(path))
        } catch (_: IOException) {
            throw BankAccountsConfigException("$source cannot be read: is the file there and readable by the app?")
        } catch (_: JacksonException) {
            throw BankAccountsConfigException("$source is not JSON")
        }

    /** A field that is not a string (a number, a list) reads as missing, which the checks then name. */
    private fun entry(node: JsonNode): Entry {
        fun text(field: String): String? = node.get(field)?.takeIf(JsonNode::isString)?.stringValue()
        return Entry(text("code"), text("bank"), text("name"), text("currency"), text("iban"), text("statements"))
    }

    /** The entry as an account, or null after adding each of its problems to [problems]. */
    private fun check(
        index: Int,
        entry: Entry,
        problems: MutableList<String>,
    ): ConfiguredBankAccount? {
        val code = entry.code?.trim().orEmpty()
        val name = entry.name?.trim().orEmpty()
        val format = BankFormat.of(entry.bank.orEmpty())
        val currency = entry.currency?.let(CurrencyCode::ofOrNull)
        val statements = StatementCadence.entries.firstOrNull { it.name == entry.statements }
        val found =
            listOfNotNull(
                "code must be lowercase letters, digits and dashes ([a-z0-9-]+)".takeUnless { CODE.matches(code) },
                "name is blank".takeIf { name.isEmpty() },
                "bank must be one of ${BankFormat.entries.joinToString { it.bank }}".takeIf { format == null },
                "currency must be an ISO 4217 code such as HUF".takeIf { currency == null },
                "currency must be $BINX_CURRENCY for a ${BinxCsv.BANK} account"
                    .takeIf { format == BankFormat.BINX && currency != null && currency.code != BINX_CURRENCY },
                "statements must be ${StatementCadence.entries.joinToString(" or ")}".takeIf { statements == null },
            )
        val label = if (CODE.matches(code)) "account '$code'" else "account #${index + 1}"
        problems += found.map { "$label: $it" }
        if (found.isNotEmpty()) return null
        return if (format != null && currency != null && statements != null) {
            ConfiguredBankAccount(code, format.bank, name, currency.code, entry.iban?.trim()?.ifEmpty { null }, statements)
        } else {
            null
        }
    }

    private fun duplicates(
        accounts: List<ConfiguredBankAccount>,
        key: (ConfiguredBankAccount) -> String,
        field: String,
        problems: MutableList<String>,
    ) {
        accounts
            .groupBy(key)
            .filterValues { it.size > 1 }
            .values
            .forEach { same -> problems += "account '${same.last().code}': $field is the same as account '${same.first().code}'s" }
    }

    /** One entry as written, every field possibly missing. */
    private data class Entry(
        val code: String?,
        val bank: String?,
        val name: String?,
        val currency: String?,
        val iban: String?,
        val statements: String?,
    )

    private companion object {
        val CODE = Regex("[a-z0-9-]+")

        /** BinX holds forint e-money only. */
        const val BINX_CURRENCY = "HUF"
    }
}
