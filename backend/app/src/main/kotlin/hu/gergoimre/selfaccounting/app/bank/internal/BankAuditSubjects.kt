package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.bank.api.BankImportId
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names a bank row in the audit log by its date, amount and party, and a statement import by its file. */
@Component
class BankAuditSubjects(
    private val transactions: BankTransactionRepository,
    private val imports: BankImportRepository,
) : AuditSubjects {
    override val types = setOf(TRANSACTION, IMPORT)

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> {
        val ids = refs.mapNotNull(Ids::parseOrNull)
        return when (type) {
            TRANSACTION -> {
                transactions.findAll(ids.map(::BankTransactionId)).associate { row ->
                    row.id.toString() to
                        AuditSubject(
                            Catalog.text(
                                "audit.subject.bank_transaction",
                                "date" to row.bookedAt.toLocalDate(),
                                "amount" to row.amount.amount,
                                "currency" to row.amount.currency.code,
                                "party" to (row.counterparty?.takeIf { it.isNotBlank() } ?: row.description),
                            ),
                        )
                }
            }

            else -> {
                imports.findAll(ids.map(::BankImportId)).associate { import ->
                    import.id.toString() to
                        AuditSubject(
                            Catalog.text(
                                "audit.subject.bank_import",
                                "file" to (import.fileName?.takeIf { it.isNotBlank() } ?: Catalog.text("audit.subject.noFileName")),
                                "date" to import.importedAt.toLocalDate(),
                            ),
                        )
                }
            }
        }
    }

    private companion object {
        const val TRANSACTION = "bank_transaction"
        const val IMPORT = "bank_import"
    }
}
