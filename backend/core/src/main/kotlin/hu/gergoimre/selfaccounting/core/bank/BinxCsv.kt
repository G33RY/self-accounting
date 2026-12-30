package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.time.DateRange
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Reads the BinX "Tranzakció export" CSV: five key/value lines (the accounts, the period, the
 * currency), a `,` separator line, then one row per movement. The export names its period, so an
 * export with no rows still says which days it covers. Unlike Revolut there is no balance column, so
 * nothing can detect a missing row; instead every row must sit inside the period, carry the bank's
 * id, and be one of the four movement codes this app knows. Anything else blocks the import.
 */
object BinxCsv {
    const val BANK = "BinX"

    /** Movement codes: instant transfer in (top-up), out (e-money redeemed), transaction fee, card purchase. */
    const val TOP_UP = "CDPT"
    const val TRANSFER_OUT = "DMCT"
    const val FEE = "CHRG"
    const val CARD = "CAPA"
    private val CODES = listOf(TOP_UP, TRANSFER_OUT, FEE, CARD)

    private val KEYS =
        listOf("Konverziós számla száma", "E-pénz rendelkezési számla száma", "Időszak kezdete", "Időszak vége", "Devizanem")
    private val SEPARATOR = listOf("", "")
    val COLUMNS =
        listOf(
            "Értéknap",
            "Könyvelés napja",
            "Terhelés vagy jóváírás (T/J)",
            "Összeg",
            "Tranzakció típusa",
            "Tranzakciós kód",
            "Partner neve",
            "Partner bankszámlaszáma",
            "Közlemény",
            "Tranzakció azonosító",
        )
    private const val HEADER_LINES = 7
    private val DATE = DateTimeFormatter.ofPattern("uuuu.MM.dd")
    private val WHOLE_NUMBER = Regex("-?\\d+")

    fun parse(
        text: String,
        accountCurrency: CurrencyCode,
    ): StatementImport =
        try {
            read(Csv.parse(text), accountCurrency)
        } catch (e: CsvFormatException) {
            StatementImport(
                emptyList(),
                emptyList(),
                listOf(Template("issue.CSV_MALFORMED", "{problem}").issue(blocking = true, "problem" to e.problem)),
            )
        } catch (e: ExportRefused) {
            StatementImport(emptyList(), emptyList(), listOf(e.issue), e.period)
        }

    private fun read(
        rows: List<List<String>>,
        accountCurrency: CurrencyCode,
    ): StatementImport {
        layoutProblem(rows)?.let { throw ExportRefused(it) }
        val header = KEYS.zip(rows.take(KEYS.size).map { it[1].trim() }).toMap()
        val period = period(header.getValue("Időszak kezdete"), header.getValue("Időszak vége"))
        val currency = header.getValue("Devizanem")
        if (currency != accountCurrency.code) {
            throw ExportRefused(
                Template(
                    "issue.STATEMENT_CURRENCY_MISMATCH",
                    "The export is in {currency}, but the account is in {accountCurrency}: is this the right account's export?",
                ).issue(blocking = true, "currency" to currency, "accountCurrency" to accountCurrency.code),
                period.range,
            )
        }
        val account = header.getValue("Konverziós számla száma")
        val issues = mutableListOf<Issue>()
        val booked = mutableListOf<Pair<Int, BankTransaction>>()
        rows.drop(HEADER_LINES).forEachIndexed { index, cells ->
            val line = index + HEADER_LINES + 1
            try {
                booked += line to RowReader(line, cells).read(account, accountCurrency, period)
            } catch (e: RowRefused) {
                issues += e.issue
            }
        }
        duplicates(booked, issues)
        return StatementImport(booked.map { it.second }, emptyList(), issues, period.range)
    }

    /** The first line that is not where the BinX layout has it; null when the header is the known one. */
    private fun layoutProblem(rows: List<List<String>>): Issue? {
        val expected = KEYS.map { "$it,…" } + "," + COLUMNS.joinToString(",")
        val firstBad =
            (0 until HEADER_LINES).firstOrNull { i ->
                val cells = rows.getOrNull(i) ?: return@firstOrNull true
                when {
                    i < KEYS.size -> cells.size != 2 || cells[0].trim() != KEYS[i]
                    i == KEYS.size -> cells != SEPARATOR
                    else -> cells.map(String::trim) != COLUMNS
                }
            } ?: return null
        return Template(
            "issue.UNKNOWN_LAYOUT.binx",
            "This is not the BinX transaction export this app knows: line {line} should be {expected}",
        ).issue(blocking = true, "line" to firstBad + 1, "expected" to expected[firstBad])
    }

    /** The period the header names: two dates, the start first. */
    private fun period(
        start: String,
        end: String,
    ): Period {
        val from = parseDate(start)
        val to = parseDate(end)
        if (from == null || to == null || to.isBefore(from)) {
            throw ExportRefused(
                Template(
                    "issue.UNKNOWN_LAYOUT.binxPeriod",
                    "The BinX export's period ({start} – {end}) is not two yyyy.MM.dd dates with the start first",
                ).issue(blocking = true, "start" to start, "end" to end),
            )
        }
        return Period(from, to)
    }

    private fun parseDate(value: String): LocalDate? =
        try {
            LocalDate.parse(value, DATE)
        } catch (_: DateTimeParseException) {
            null
        }

    /** The export's period with both ends known. */
    private data class Period(
        val start: LocalDate,
        val end: LocalDate,
    ) {
        val range: DateRange get() = DateRange(start, end)

        fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(end)
    }

    /** The whole export is refused: nothing in it is booked. */
    private class ExportRefused(
        val issue: Issue,
        val period: DateRange? = null,
    ) : RuntimeException(issue.message)

    /** One row is refused, which blocks the import; the other rows are still read, so every problem is listed. */
    private class RowRefused(
        val issue: Issue,
    ) : RuntimeException(issue.message)

    /** Two rows that are the same movement: the export repeats itself, which must not be booked twice or guessed. */
    private fun duplicates(
        booked: List<Pair<Int, BankTransaction>>,
        issues: MutableList<Issue>,
    ) {
        val firstLine = mutableMapOf<String, Int>()
        for ((line, t) in booked) {
            val first = firstLine.putIfAbsent(t.dedupeKey, line) ?: continue
            issues +=
                Template("issue.DUPLICATE_ROW", "Line {line} repeats line {first}: the same transaction twice in one export")
                    .issue(blocking = true, "line" to line, "first" to first)
        }
    }

    /** One data row; a problem is thrown as [RowRefused]. */
    private class RowReader(
        private val line: Int,
        private val cells: List<String>,
    ) {
        fun read(
            account: String,
            currency: CurrencyCode,
            period: Period,
        ): BankTransaction {
            if (cells.size != COLUMNS.size) {
                refuse(
                    Template("issue.ROW_SHAPE", "Line {line} has {fields} {fields|field|fields}, expected {expected}")
                        .issue(blocking = true, "line" to line, "fields" to cells.size, "expected" to COLUMNS.size),
                )
            }
            val row = COLUMNS.zip(cells.map(String::trim)).toMap()
            val code = row.getValue("Tranzakciós kód")
            if (code !in CODES) {
                refuse(
                    Template(
                        "issue.UNKNOWN_TRANSACTION_CODE",
                        "Line {line}: transaction code '{code}' is not one this app knows ({known})",
                    ).issue(blocking = true, "line" to line, "code" to code, "known" to CODES.joinToString(", ")),
                )
            }
            val valueDate = date(row.getValue("Értéknap"))
            val bookingDate = date(row.getValue("Könyvelés napja"))
            if (!period.contains(bookingDate)) {
                refuse(
                    Template("issue.ROW_OUTSIDE_PERIOD", "Line {line}: booked on {date}, outside the export's period {start} – {end}")
                        .issue(blocking = true, "line" to line, "date" to bookingDate, "start" to period.start, "end" to period.end),
                )
            }
            val amount = amount(row.getValue("Összeg"), row.getValue("Terhelés vagy jóváírás (T/J)"))
            val reference = row.getValue("Tranzakció azonosító")
            if (reference.isEmpty()) {
                refuse(Template("issue.ROW_UNREADABLE.reference", "Line {line}: no transaction id").issue(blocking = true, "line" to line))
            }
            return BankTransaction(
                bank = BANK,
                account = account,
                type = code,
                startedAt = valueDate.atStartOfDay(),
                bookedAt = bookingDate.atStartOfDay(),
                description = row.getValue("Közlemény").ifEmpty { row.getValue("Tranzakció típusa") },
                // A fee's partner name is only the fee's own name; a card purchase's account field is the owner's masked card.
                counterparty = row.getValue("Partner neve").takeIf { code != FEE && it.isNotEmpty() },
                amount = Money(amount, currency),
                fee = Money(BigDecimal.ZERO, currency),
                currency = currency,
                balance = null,
                counterpartyAccount = row.getValue("Partner bankszámlaszáma").takeIf { code != CARD && it.isNotEmpty() },
                bankReference = reference,
            )
        }

        private fun date(value: String): LocalDate =
            parseDate(value) ?: refuse(
                Template("issue.ROW_UNREADABLE.date", "Line {line}: bad date ({value})")
                    .issue(blocking = true, "line" to line, "value" to value),
            )

        /** A whole forint amount whose sign agrees with the debit (T) or credit (J) mark. */
        private fun amount(
            value: String,
            direction: String,
        ): BigDecimal {
            if (!WHOLE_NUMBER.matches(value)) {
                refuse(
                    Template("issue.ROW_UNREADABLE.amount", "Line {line}: bad amount ({value})")
                        .issue(blocking = true, "line" to line, "value" to value),
                )
            }
            val amount = BigDecimal(value)
            val agrees =
                when (direction) {
                    "T" -> amount.signum() < 0
                    "J" -> amount.signum() > 0
                    else -> false
                }
            if (!agrees) {
                refuse(
                    Template(
                        "issue.ROW_SIGN_MISMATCH",
                        "Line {line}: marked '{direction}' (T debit, J credit) but the amount is {amount}",
                    ).issue(blocking = true, "line" to line, "direction" to direction, "amount" to value),
                )
            }
            return amount
        }

        private fun refuse(issue: Issue): Nothing = throw RowRefused(issue)
    }
}
