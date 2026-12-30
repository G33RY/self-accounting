package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankAccount
import hu.gergoimre.selfaccounting.app.bank.api.BankAccountId
import hu.gergoimre.selfaccounting.app.bank.api.StatementCadence
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.BankAccountRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BANK_ACCOUNT
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BANK_IMPORT
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock

/** The `bank_account` rows. */
@Repository
class BankAccountRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    /** Inserts the configured account, or updates the one with the same code, which keeps its id. */
    fun upsert(seed: ConfiguredBankAccount) {
        val now = clock.instant().utc()
        dsl
            .insertInto(BANK_ACCOUNT)
            .set(BANK_ACCOUNT.ID, Ids.newId(clock))
            .set(BANK_ACCOUNT.CODE, seed.code)
            .set(BANK_ACCOUNT.BANK, seed.bank)
            .set(BANK_ACCOUNT.NAME, seed.name)
            .set(BANK_ACCOUNT.CURRENCY, seed.currency)
            .set(BANK_ACCOUNT.IBAN, seed.iban)
            .set(BANK_ACCOUNT.STATEMENTS, seed.statements.name)
            .set(BANK_ACCOUNT.CREATED_AT, now)
            .set(BANK_ACCOUNT.UPDATED_AT, now)
            .onConflict(BANK_ACCOUNT.CODE)
            .doUpdate()
            .set(BANK_ACCOUNT.BANK, DSL.excluded(BANK_ACCOUNT.BANK))
            .set(BANK_ACCOUNT.NAME, DSL.excluded(BANK_ACCOUNT.NAME))
            .set(BANK_ACCOUNT.CURRENCY, DSL.excluded(BANK_ACCOUNT.CURRENCY))
            .set(BANK_ACCOUNT.IBAN, DSL.excluded(BANK_ACCOUNT.IBAN))
            .set(BANK_ACCOUNT.STATEMENTS, DSL.excluded(BANK_ACCOUNT.STATEMENTS))
            .set(BANK_ACCOUNT.UPDATED_AT, DSL.excluded(BANK_ACCOUNT.UPDATED_AT))
            .execute()
    }

    /** Every stored account as far as the configuration may change it, with whether it has imports. */
    fun stored(): List<StoredBankAccount> {
        val hasImports = DSL.field(DSL.exists(DSL.selectOne().from(BANK_IMPORT).where(BANK_IMPORT.BANK_ACCOUNT_ID.eq(BANK_ACCOUNT.ID))))
        return dsl
            .select(BANK_ACCOUNT.CODE, BANK_ACCOUNT.BANK, BANK_ACCOUNT.CURRENCY, hasImports)
            .from(BANK_ACCOUNT)
            .fetch { r ->
                StoredBankAccount(
                    checkNotNull(r[BANK_ACCOUNT.CODE]) { "bank_account.code is null" },
                    checkNotNull(r[BANK_ACCOUNT.BANK]) { "bank_account.bank is null" },
                    checkNotNull(r[BANK_ACCOUNT.CURRENCY]) { "bank_account.currency is null" },
                    r[hasImports] == true,
                )
            }
    }

    /** Removes the accounts not in [codes] that have no imports (so no transactions either). */
    fun deleteUnlisted(codes: Collection<String>) {
        dsl
            .deleteFrom(BANK_ACCOUNT)
            .where(BANK_ACCOUNT.CODE.notIn(codes))
            .andNotExists(DSL.selectOne().from(BANK_IMPORT).where(BANK_IMPORT.BANK_ACCOUNT_ID.eq(BANK_ACCOUNT.ID)))
            .execute()
    }

    fun list(): List<BankAccount> = dsl.selectFrom(BANK_ACCOUNT).orderBy(BANK_ACCOUNT.ID).fetch(::map)

    fun find(id: BankAccountId): BankAccount? = dsl.selectFrom(BANK_ACCOUNT).where(BANK_ACCOUNT.ID.eq(id.value)).fetchOne(::map)

    /** The names the bank prints on transfers between the owner's accounts. */
    fun names(): List<String> =
        dsl
            .select(BANK_ACCOUNT.NAME)
            .from(BANK_ACCOUNT)
            .fetch(BANK_ACCOUNT.NAME)
            .map { checkNotNull(it) { "bank_account.name is null" } }

    private fun map(r: BankAccountRecord) =
        BankAccount(
            BankAccountId(r.id),
            r.code,
            r.bank,
            r.name,
            r.currency,
            r.iban,
            StatementCadence.valueOf(
                checkNotNull(r.statements) {
                    "bank_account.statements is null"
                },
            ),
        )
}
