package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.time.DateRange
import java.time.LocalDateTime

/**
 * One booked bank movement, as the bank reported it. [amount] is signed (credit positive), [fee] is
 * what the bank charged on top, [balance] the account balance after it when the bank reports one.
 * Times are the bank's local wall-clock time (no zone in the export).
 */
data class BankTransaction(
    val bank: String,
    val account: String,
    val type: String,
    val startedAt: LocalDateTime,
    /** When the money actually moved: this is the credit date átalány revenue is recognised on. */
    val bookedAt: LocalDateTime,
    val description: String,
    /** Counterparty name read from the description, when the bank's wording gives one. */
    val counterparty: String?,
    val amount: Money,
    val fee: Money,
    val currency: CurrencyCode,
    val balance: Money?,
    /** The other party's account as the bank printed it, when the export has one (BinX); null for Revolut. */
    val counterpartyAccount: String? = null,
    /** The bank's own id of the movement (BinX); null when the bank gives none (Revolut). */
    val bankReference: String? = null,
) {
    init {
        require(amount.currency == currency && fee.currency == currency && (balance == null || balance.currency == currency)) {
            "Amount, fee and balance must be in the row's currency $currency"
        }
    }

    /**
     * Stable identity for de-duplicating overlapping exports. With the bank's id, the id with the type
     * and amount (BinX books a transfer and its fee under one id); without one (Revolut), the row's
     * whole content.
     */
    val dedupeKey: String
        get() =
            if (bankReference != null) {
                listOf(bank, bankReference, type, amount.amount.toPlainString(), currency.code).joinToString("|")
            } else {
                contentKey
            }

    private val contentKey: String
        get() =
            listOf(
                bank,
                account,
                startedAt,
                bookedAt,
                description,
                // The amounts exactly as the bank printed them: a rescaled amount would change the key and
                // duplicate the row on the next import.
                amount.amount.toPlainString(),
                currency.code,
                balance?.amount?.toPlainString(),
            ).joinToString("|")
}

data class StatementImport(
    val transactions: List<BankTransaction>,
    /** Rows not booked (pending, declined, reverted): kept out of the books, listed so nothing vanishes silently. */
    val skipped: List<Text>,
    val issues: List<Issue>,
    /** The days the export says it covers, when it says so (BinX); null for Revolut, whose file does not. */
    val period: DateRange? = null,
) {
    val isBlocked: Boolean get() = issues.any { it.blocking }
}
