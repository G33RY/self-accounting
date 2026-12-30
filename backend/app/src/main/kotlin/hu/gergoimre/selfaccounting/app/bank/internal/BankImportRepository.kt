package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankAccount
import hu.gergoimre.selfaccounting.app.bank.api.BankAccountId
import hu.gergoimre.selfaccounting.app.bank.api.BankImportId
import hu.gergoimre.selfaccounting.app.bank.api.ImportedStatement
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.records.BankImportRecord
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BANK_IMPORT
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.BANK_TRANSACTION
import hu.gergoimre.selfaccounting.core.bank.StatementImport
import hu.gergoimre.selfaccounting.core.time.DateRange
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import hu.gergoimre.selfaccounting.core.bank.BankTransaction as ParsedBankTransaction

/** The `bank_import` rows and the transactions an import adds. */
@Repository
class BankImportRepository(
    private val dsl: DSLContext,
    private val json: Json,
    private val clock: Clock,
) {
    fun list(accountId: BankAccountId?): List<BankImport> =
        dsl
            .selectFrom(BANK_IMPORT)
            .where(listOfNotNull(accountId?.let { BANK_IMPORT.BANK_ACCOUNT_ID.eq(it.value) }))
            .orderBy(BANK_IMPORT.ID.desc())
            .limit(LIST_LIMIT)
            .fetch(::map)

    fun findAll(ids: Collection<BankImportId>): List<BankImport> =
        dsl
            .selectFrom(BANK_IMPORT)
            .where(BANK_IMPORT.ID.`in`(ids.map { it.value }))
            .fetch(::map)

    /** Latest booked time imported for the account, for the monthly "upload the statement" reminder. */
    fun lastBookedAt(accountId: BankAccountId): LocalDateTime? =
        dsl
            .select(DSL.max(BANK_TRANSACTION.BOOKED_AT))
            .from(BANK_TRANSACTION)
            .where(BANK_TRANSACTION.BANK_ACCOUNT_ID.eq(accountId.value))
            .fetchSingle()
            .value1()

    /** Every imported (not blocked) statement. */
    fun importedStatements(): List<ImportedStatement> =
        dsl
            .select(
                BANK_IMPORT.BANK_ACCOUNT_ID,
                BANK_IMPORT.IMPORTED_AT,
                BANK_IMPORT.FIRST_BOOKED_AT,
                BANK_IMPORT.PERIOD_START,
                BANK_IMPORT.PERIOD_END,
            ).from(BANK_IMPORT)
            .where(BANK_IMPORT.STATUS.eq(ImportStatus.IMPORTED.name))
            .fetch { r ->
                ImportedStatement(
                    BankAccountId(checkNotNull(r[BANK_IMPORT.BANK_ACCOUNT_ID]) { "bank_import.bank_account_id is null" }),
                    checkNotNull(r[BANK_IMPORT.IMPORTED_AT]) { "bank_import.imported_at is null" }.toInstant(),
                    r[BANK_IMPORT.FIRST_BOOKED_AT],
                    r[BANK_IMPORT.PERIOD_START]?.let { DateRange(it, r[BANK_IMPORT.PERIOD_END]) },
                )
            }

    /** Whether the account has a statement imported at or after [since]. */
    fun importedSince(
        accountId: BankAccountId,
        since: Instant,
    ): Boolean =
        dsl.fetchCount(
            BANK_IMPORT,
            BANK_IMPORT.BANK_ACCOUNT_ID
                .eq(accountId.value)
                .and(BANK_IMPORT.STATUS.eq(ImportStatus.IMPORTED.name))
                .and(BANK_IMPORT.IMPORTED_AT.ge(since.utc())),
        ) > 0

    /** Records the import and, unless the parser blocked it, adds its new rows (unclassified). */
    fun store(
        account: BankAccount,
        fileName: String?,
        sha: String,
        key: String,
        parsed: StatementImport,
        actor: String,
    ): BankImport {
        val blocked = parsed.isBlocked
        val now = clock.instant().utc()
        val importId =
            dsl
                .insertInto(BANK_IMPORT)
                .set(BANK_IMPORT.ID, Ids.newId(clock))
                .set(BANK_IMPORT.BANK_ACCOUNT_ID, account.id.value)
                .set(BANK_IMPORT.FILE_NAME, fileName)
                .set(BANK_IMPORT.SHA256, sha)
                .set(BANK_IMPORT.DOCUMENT_KEY, key)
                .set(BANK_IMPORT.STATUS, if (blocked) ImportStatus.BLOCKED.name else ImportStatus.IMPORTED.name)
                .set(BANK_IMPORT.SKIPPED, jsonb(parsed.skipped))
                .set(BANK_IMPORT.ISSUES, jsonb(parsed.issues))
                .set(BANK_IMPORT.FIRST_BOOKED_AT, parsed.transactions.minOfOrNull { it.bookedAt })
                .set(BANK_IMPORT.LAST_BOOKED_AT, parsed.transactions.maxOfOrNull { it.bookedAt })
                .set(BANK_IMPORT.PERIOD_START, parsed.period?.start)
                .set(BANK_IMPORT.PERIOD_END, parsed.period?.end)
                .set(BANK_IMPORT.IMPORTED_BY, actor)
                .set(BANK_IMPORT.IMPORTED_AT, now)
                .set(BANK_IMPORT.CREATED_AT, now)
                .set(BANK_IMPORT.UPDATED_AT, now)
                .returning(BANK_IMPORT.ID)
                .fetchSingle(BANK_IMPORT.ID)
                .let { BankImportId(checkNotNull(it) { "bank_import.id is null" }) }
        if (!blocked) {
            val added = parsed.transactions.sumOf { addTransaction(account, importId, it, now) }
            dsl
                .update(BANK_IMPORT)
                .set(BANK_IMPORT.ROWS_NEW, added)
                .set(BANK_IMPORT.ROWS_DUPLICATE, parsed.transactions.size - added)
                .set(BANK_IMPORT.UPDATED_AT, now)
                .where(BANK_IMPORT.ID.eq(importId.value))
                .execute()
        }
        return dsl
            .selectFrom(BANK_IMPORT)
            .where(BANK_IMPORT.ID.eq(importId.value))
            .fetchSingle(::map)
    }

    /** Adds one parsed row unless the account already has it (the dedupe key); 1 if added. */
    private fun addTransaction(
        account: BankAccount,
        importId: BankImportId,
        t: ParsedBankTransaction,
        now: OffsetDateTime,
    ): Int =
        dsl
            .insertInto(BANK_TRANSACTION)
            .set(BANK_TRANSACTION.ID, Ids.newId(clock))
            .set(BANK_TRANSACTION.BANK_ACCOUNT_ID, account.id.value)
            .set(BANK_TRANSACTION.BANK_IMPORT_ID, importId.value)
            .set(BANK_TRANSACTION.BANK, t.bank)
            .set(BANK_TRANSACTION.PRODUCT, t.account)
            .set(BANK_TRANSACTION.TYPE, t.type)
            .set(BANK_TRANSACTION.STARTED_AT, t.startedAt)
            .set(BANK_TRANSACTION.BOOKED_AT, t.bookedAt)
            .set(BANK_TRANSACTION.DESCRIPTION, t.description)
            .set(BANK_TRANSACTION.COUNTERPARTY, t.counterparty)
            .set(BANK_TRANSACTION.COUNTERPARTY_ACCOUNT, t.counterpartyAccount)
            .set(BANK_TRANSACTION.BANK_REFERENCE, t.bankReference)
            // Stored exactly as parsed: the scale is part of core's dedupe key.
            .set(BANK_TRANSACTION.AMOUNT, t.amount.amount)
            .set(BANK_TRANSACTION.FEE, t.fee.amount)
            .set(BANK_TRANSACTION.CURRENCY, t.currency.code)
            .set(BANK_TRANSACTION.BALANCE, t.balance?.amount)
            .set(BANK_TRANSACTION.DEDUPE_KEY, t.dedupeKey)
            .set(BANK_TRANSACTION.CLASSIFICATION_STATUS, ClassificationStatus.UNCLASSIFIED.name)
            .set(BANK_TRANSACTION.CREATED_AT, now)
            .set(BANK_TRANSACTION.UPDATED_AT, now)
            .onConflict(BANK_TRANSACTION.BANK_ACCOUNT_ID, BANK_TRANSACTION.DEDUPE_KEY)
            .doNothing()
            .execute()

    private fun jsonb(value: Any): JSONB = JSONB.valueOf(json.write(value))

    private fun map(r: BankImportRecord) =
        BankImport(
            id = BankImportId(r.id),
            bankAccountId = BankAccountId(r.bankAccountId),
            fileName = r.fileName,
            status = ImportStatus.valueOf(r.status),
            rowsNew = checkNotNull(r.rowsNew) { "rows_new is null" },
            rowsDuplicate = checkNotNull(r.rowsDuplicate) { "rows_duplicate is null" },
            skipped = json.read(checkNotNull(r.skipped) { "skipped is null" }.data()),
            issues = json.read(checkNotNull(r.issues) { "issues is null" }.data()),
            firstBookedAt = r.firstBookedAt,
            lastBookedAt = r.lastBookedAt,
            periodStart = r.periodStart,
            periodEnd = r.periodEnd,
            importedBy = r.importedBy,
            // Read in UTC as the JDBC driver always gave it, whatever offset jOOQ parses.
            importedAt = r.importedAt.toInstant().utc(),
        )

    private companion object {
        const val LIST_LIMIT = 200
    }
}
