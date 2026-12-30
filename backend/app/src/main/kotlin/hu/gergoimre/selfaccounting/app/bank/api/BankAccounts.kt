package hu.gergoimre.selfaccounting.app.bank.api

import hu.gergoimre.selfaccounting.app.bank.internal.BankAccountRepository
import hu.gergoimre.selfaccounting.app.bank.internal.BankAccountsConfig
import hu.gergoimre.selfaccounting.app.bank.internal.BankAccountsConfigException
import hu.gergoimre.selfaccounting.app.bank.internal.BankImportRepository
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.core.time.DateRange
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant

data class BankAccount(
    val id: BankAccountId,
    val code: String,
    val bank: String,
    val name: String,
    val currency: String,
    val iban: String?,
    /** How often the account's statement is due. */
    val statements: StatementCadence,
)

/**
 * Bank accounts come from the deployment's configuration ([BankAccountsConfig]: BANK_ACCOUNTS_FILE, else
 * `app.bank-accounts`), made to match it at start, in the serving app and in the deploy's migrate run.
 */
@Service
class BankAccounts(
    private val accounts: BankAccountRepository,
    private val imports: BankImportRepository,
    private val config: BankAccountsConfig,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    /**
     * Makes the stored accounts the configured list: each is upserted by code, so an existing one keeps
     * its id, imports and transactions; one no longer listed is removed. A list that breaks a rule, or
     * that would drop or change an account with imports, stops the start ([BankAccountsConfigException]).
     */
    @EventListener(ApplicationReadyEvent::class)
    fun seed() {
        val configured = config.accounts()
        tx.executeWithoutResult {
            config.checkAgainstStored(configured, accounts.stored())
            configured.forEach(accounts::upsert)
            accounts.deleteUnlisted(configured.map { it.code })
        }
    }

    fun list(): List<BankAccount> = accounts.list()

    fun get(id: BankAccountId): BankAccount = accounts.find(id) ?: throw BankError.BANK_ACCOUNT_NOT_FOUND.exception("id" to id)

    /** Whether the account has a statement imported at or after [since]. */
    fun importedSince(
        id: BankAccountId,
        since: Instant,
    ): Boolean = imports.importedSince(id, since)

    /** The days each account's imported statements cover, by account ([ImportedStatement.covered]). */
    fun coverage(): Map<BankAccountId, List<DateRange>> {
        val byAccount = imports.importedStatements().groupBy { it.accountId }
        return list().associate { account -> account.id to byAccount[account.id].orEmpty().mapNotNull { it.covered(clock.zone) } }
    }

    /** Whether the account's imported statements together cover every day of [range]. */
    fun covers(
        id: BankAccountId,
        range: DateRange,
    ): Boolean = ImportedStatement.coverEvery(coverage()[id].orEmpty(), range)

    /** Whether there are accounts with [cadence] and each has statements covering every day of [range]. */
    fun statementsUploaded(
        cadence: StatementCadence,
        range: DateRange,
    ): Boolean {
        val coverage = coverage()
        val accounts = list().filter { it.statements == cadence }
        return accounts.isNotEmpty() && accounts.all { ImportedStatement.coverEvery(coverage[it.id].orEmpty(), range) }
    }
}
