package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.NameKey
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Reads the Revolut statement CSV (app: Statement → Excel/CSV). The file has no transaction id, no
 * counterparty account and no time zone, so the reader:
 *  - books only COMPLETED rows and lists the others as skipped;
 *  - checks the running balance row by row, per currency, so a missing or edited row blocks the import
 *    instead of silently dropping revenue;
 *  - refuses a header it does not know, because a changed layout must not be guessed.
 */
object RevolutCsv {
    const val BANK = "Revolut"

    val HEADER = listOf("Type", "Product", "Started Date", "Completed Date", "Description", "Amount", "Fee", "Currency", "State", "Balance")

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val NOT_BOOKED = setOf("PENDING", "DECLINED", "REVERTED", "FAILED")
    private val INCOMING = Regex("^Payment from (.+)$")
    private val OUTGOING = Regex("^To (.+)$")

    /**
     * The other party a row's wording names: "Payment from …" and "To …" for transfers; a card
     * payment or refund prints only the merchant, as its whole description. Other rows (cash, fees,
     * exchanges) have none.
     */
    fun counterparty(
        type: String,
        description: String,
    ): String? =
        (INCOMING.find(description) ?: OUTGOING.find(description))?.groupValues?.get(1)
            ?: description.trim().takeIf { it.isNotEmpty() && isCard(type) }

    /** A card payment or refund, however the export spells the type (`CARD_PAYMENT`, `Card Payment`). */
    fun isCard(type: String): Boolean = NameKey.fold(type).replace(" ", "") in CARD_TYPES

    private val CARD_TYPES = setOf("CARDPAYMENT", "CARDREFUND")

    fun parse(text: String): StatementImport {
        val rows =
            try {
                Csv.parse(text)
            } catch (e: CsvFormatException) {
                return StatementImport(
                    emptyList(),
                    emptyList(),
                    listOf(Template("issue.CSV_MALFORMED", "{problem}").issue(blocking = true, "problem" to e.problem)),
                )
            }
        if (rows.isEmpty() || rows[0].map(String::trim) != HEADER) {
            return StatementImport(
                emptyList(),
                emptyList(),
                listOf(
                    Template("issue.UNKNOWN_LAYOUT", "Header {header} is not the Revolut layout this app knows: {expected}")
                        .issue(blocking = true, "header" to rows.firstOrNull().toString(), "expected" to HEADER),
                ),
            )
        }

        val issues = mutableListOf<Issue>()
        val skipped = mutableListOf<Text>()
        val booked = mutableListOf<BankTransaction>()
        rows.drop(1).forEachIndexed { index, cells ->
            val line = index + 2
            if (cells.size != HEADER.size) {
                issues +=
                    Template("issue.ROW_SHAPE", "Line {line} has {fields} {fields|field|fields}, expected {expected}")
                        .issue(blocking = true, "line" to line, "fields" to cells.size, "expected" to HEADER.size)
                return@forEachIndexed
            }
            val row = HEADER.zip(cells.map(String::trim)).toMap()
            val state = row.getValue("State")
            when (state) {
                "COMPLETED" -> {
                    toTransaction(row, line, issues)?.let(booked::add)
                }

                in NOT_BOOKED -> {
                    skipped += skippedRow(line, state, row)
                }

                else -> {
                    issues +=
                        Template("issue.UNKNOWN_STATE", "Line {line} has state '{state}'").issue(
                            blocking = true,
                            "line" to line,
                            "state" to state,
                        )
                }
            }
        }
        checkBalances(booked, issues)
        return StatementImport(booked, skipped, issues)
    }

    private fun skippedRow(
        line: Int,
        state: String,
        row: Map<String, String>,
    ): Text =
        Template("bank.skipped", "Line {line}: {state} {description} {amount#money:currency}").text(
            "line" to line,
            "state" to state,
            "description" to row["Description"].toString(),
            "amount" to row["Amount"].toString(),
            "currency" to row["Currency"].toString(),
        )

    private fun toTransaction(
        row: Map<String, String>,
        line: Int,
        issues: MutableList<Issue>,
    ): BankTransaction? =
        try {
            val description = row.getValue("Description")
            val currency =
                CurrencyCode.ofOrNull(row.getValue("Currency")) ?: run {
                    issues +=
                        Template("issue.ROW_UNREADABLE.currency", "Line {line}: unknown currency ({value})").issue(
                            blocking = true,
                            "line" to line,
                            "value" to row.getValue("Currency"),
                        )
                    return null
                }
            BankTransaction(
                bank = BANK,
                account = row.getValue("Product"),
                type = row.getValue("Type"),
                startedAt = LocalDateTime.parse(row.getValue("Started Date"), TIME),
                bookedAt = LocalDateTime.parse(row.getValue("Completed Date"), TIME),
                description = description,
                counterparty = counterparty(row.getValue("Type"), description),
                amount = Money(BigDecimal(row.getValue("Amount")), currency),
                fee = Money(BigDecimal(row.getValue("Fee")), currency),
                currency = currency,
                balance = row.getValue("Balance").takeIf { it.isNotEmpty() }?.let { Money(BigDecimal(it), currency) },
            )
        } catch (e: DateTimeParseException) {
            issues +=
                Template("issue.ROW_UNREADABLE.date", "Line {line}: bad date ({value})").issue(
                    blocking = true,
                    "line" to line,
                    "value" to e.parsedString.toString(),
                )
            null
        } catch (e: NumberFormatException) {
            issues +=
                Template("issue.ROW_UNREADABLE.amount", "Line {line}: bad amount ({value})").issue(
                    blocking = true,
                    "line" to line,
                    "value" to e.message.toString(),
                )
            null
        }

    /**
     * Each booked row must move the balance by amount − fee from the row before it in the same currency
     * and product. Rows are tried in file order; the first row only anchors the chain.
     */
    private fun checkBalances(
        transactions: List<BankTransaction>,
        issues: MutableList<Issue>,
    ) {
        transactions.groupBy { it.account to it.currency }.forEach { (key, chain) ->
            val account = listOf<Pair<String, Any>>("account" to key.first, "currency" to key.second)
            if (chain.any { it.balance == null }) {
                issues +=
                    Template(
                        "issue.BALANCE_MISSING",
                        "{account} {currency}: some rows have no balance, gaps cannot be detected",
                    ).issue(blocking = true, account)
                return@forEach
            }
            chain
                .zipWithNext()
                .firstOrNull { (prev, next) ->
                    (prev.balance!! + next.amount - next.fee).compareTo(next.balance!!) != 0
                }?.let { (prev, next) ->
                    issues +=
                        Template(
                            "issue.BALANCE_GAP",
                            "{account} {currency}: balance jumps from {from#money:currency} to {to#money:currency} " +
                                "at {bookedAt} '{description}' " +
                                "(expected {expected#money:currency}); a row is missing or the export is incomplete",
                        ).issue(
                            blocking = true,
                            account +
                                listOf(
                                    "from" to prev.balance!!,
                                    "to" to next.balance!!,
                                    "bookedAt" to next.bookedAt,
                                    "description" to next.description,
                                    "expected" to prev.balance + next.amount - next.fee,
                                ),
                        )
                }
        }
    }
}
