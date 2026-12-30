package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.selfaccounting.core.Template
import hu.gergoimre.selfaccounting.core.Text

/** Thrown when a CSV file is not well-formed; [problem] names the line, the exception message is its English. */
class CsvFormatException(
    val problem: Text,
) : RuntimeException(problem.english)

/**
 * Minimal RFC 4180 reader: comma-separated, fields optionally in double quotes, a doubled quote inside
 * a quoted field is a literal quote, quoted fields may contain commas and line breaks. A leading UTF-8
 * BOM is dropped. Blank lines are skipped.
 */
object Csv {
    fun parse(
        text: String,
        separator: Char = ',',
    ): List<List<String>> = CsvReader(text.removePrefix("\uFEFF"), separator).read()
}

/** One pass over [input]; its state is the row and field being read and whether a quoted field is open. */
private class CsvReader(
    private val input: String,
    private val separator: Char,
) {
    private val rows = mutableListOf<List<String>>()
    private var row = mutableListOf<String>()
    private val field = StringBuilder()
    private var inQuotes = false
    private var line = 1
    private var i = 0

    fun read(): List<List<String>> {
        while (i < input.length) {
            if (inQuotes) quoted(input[i]) else unquoted(input[i])
            i++
        }
        if (inQuotes) {
            throw CsvFormatException(
                Template("csv.unterminatedQuote", "Line {line}: unterminated quoted field").text("line" to line),
            )
        }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    private fun quoted(c: Char) {
        when {
            c == '"' && input.getOrNull(i + 1) == '"' -> {
                field.append('"')
                i++
            }

            c == '"' -> {
                inQuotes = false
            }

            else -> {
                if (c == '\n') line++
                field.append(c)
            }
        }
    }

    private fun unquoted(c: Char) {
        when {
            c == '"' && field.isEmpty() -> {
                inQuotes = true
            }

            c == '"' -> {
                throw CsvFormatException(
                    Template("csv.quoteInUnquotedField", "Line {line}: quote inside an unquoted field").text("line" to line),
                )
            }

            c == separator -> {
                endField()
            }

            c == '\r' && input.getOrNull(i + 1) == '\n' -> {
                // The CR of a CRLF: the LF that follows ends the row.
            }

            c == '\n' || c == '\r' -> {
                endRow()
                line++
            }

            else -> {
                field.append(c)
            }
        }
    }

    private fun endField() {
        row += field.toString()
        field.clear()
    }

    private fun endRow() {
        endField()
        if (!(row.size == 1 && row[0].isEmpty())) rows += row
        row = mutableListOf()
    }
}
