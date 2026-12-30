package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.bank.api.BankAccountId
import hu.gergoimre.selfaccounting.app.bank.api.BankAccounts
import hu.gergoimre.selfaccounting.app.bank.api.BankError
import hu.gergoimre.selfaccounting.app.bank.api.BankImportId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.events.BankTransactionsImported
import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.bank.BankFormat
import hu.gergoimre.selfaccounting.core.bank.StatementImport
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime

enum class ImportStatus { IMPORTED, BLOCKED }

data class BankImport(
    val id: BankImportId,
    val bankAccountId: BankAccountId,
    val fileName: String?,
    val status: ImportStatus,
    val rowsNew: Int,
    val rowsDuplicate: Int,
    val skipped: List<String>,
    val issues: List<Issue>,
    val firstBookedAt: LocalDateTime?,
    val lastBookedAt: LocalDateTime?,
    /** The first day the export says it covers (BinX); null when the file does not say (Revolut). */
    val periodStart: LocalDate?,
    /** The last day the export says it covers; null with [periodStart]. */
    val periodEnd: LocalDate?,
    val importedBy: String,
    val importedAt: OffsetDateTime,
)

/**
 * Bank statement import. A statement the parser blocks (unknown layout, balance gap) is recorded
 * with its issues but none of its rows are booked, and the owner is alerted; otherwise rows are
 * added once (the dedupe key makes overlapping exports safe) and classified.
 */
@Service
class BankImportService(
    private val imports: BankImportRepository,
    private val accounts: BankAccounts,
    private val storage: DocumentStorage,
    private val transactions: BankTransactionService,
    private val alerts: AlertService,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val events: DomainEvents,
    private val clock: Clock,
) {
    fun list(accountId: BankAccountId?): List<BankImport> = imports.list(accountId)

    /** Latest booked time imported for the account, for the monthly "upload the statement" reminder. */
    fun lastBookedAt(accountId: BankAccountId): LocalDateTime? = imports.lastBookedAt(accountId)

    fun import(
        accountId: BankAccountId,
        fileName: String?,
        bytes: ByteArray,
        actor: String,
    ): BankImport {
        val account = accounts.get(accountId)
        val format = BankFormat.of(account.bank) ?: throw BankError.BANK_IMPORT_UNSUPPORTED_BANK.exception("bank" to account.bank)
        val parsed = format.parse(decodeUtf8(bytes), CurrencyCode.of(account.currency))
        val sha = sha256Hex(bytes)
        val key = DocumentStorage.key("statements", LocalDate.now(clock), sha)
        storage.put(key, bytes, "text/csv")

        val result = tx.execute { imports.store(account, fileName, sha, key, parsed, actor) }
        audit.record(
            actor,
            AuditAction.BANK_IMPORT,
            "bank_import",
            result.id,
            mapOf(
                "status" to result.status.name,
                "new" to result.rowsNew,
                "duplicate" to result.rowsDuplicate,
            ),
        )
        if (result.status == ImportStatus.BLOCKED) {
            alerts.raise(
                code = "BANK_IMPORT_BLOCKED",
                severity = Severity.CRITICAL,
                text = Catalog.text("alert.BANK_IMPORT_BLOCKED", "fileName" to (fileName ?: "–"), "account" to account.name),
                details = parsed.issues.filter { it.blocking }.map { it.asText() },
                dedupeKey = "bank-import-blocked:${result.id}",
                subjectType = "bank_import",
                subjectId = result.id,
            )
        } else {
            transactions.classifyUnclassified(account.id)
            // After classification, so a listener sees which rows are tax payments.
            if (result.rowsNew > 0) {
                tx.executeWithoutResult {
                    events.publish { stamp -> BankTransactionsImported(result.id, result.rowsNew, stamp.eventId, stamp.occurredAt) }
                }
            }
        }
        return result
    }

    /** Revolut and BinX export UTF-8; anything else is refused rather than read with replaced characters. */
    private fun decodeUtf8(bytes: ByteArray): String =
        try {
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            throw BankError.BANK_IMPORT_NOT_UTF8.exception()
        }
}
