package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.HipaSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.QuarterSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.QuarterResult
import hu.gergoimre.selfaccounting.core.hipa.HipaResult
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException

enum class FigureUnit { THOUSAND_HUF, HUF }

/**
 * The key figures of a return, compared between the app's shadow and what the accountant filed.
 *
 * - VAT ('65): `<row>.base` and `<row>.tax` (row `01`–`86`), thousand forints as on the form. Every row
 *   the app's return fills in is needed, and always 84 (payable), 85 (refund claimed) and 86 (carried
 *   forward).
 * - 2658: `TB` and `SZOCHO`, the quarter's contribution totals in forints, both needed; `SZJA`, the
 *   quarter's SZJA advance (paid with them, declared yearly), may be added.
 * - HIPA: `tax`, the year's local business tax in forints.
 */
object ReturnFigures {
    private val VAT_KEY = Regex("(0[1-9]|[1-7]\\d|8[0-6])\\.(base|tax)")
    private val VAT_ALWAYS = listOf("84.tax", "85.tax", "86.tax")
    private val CONTRIBUTIONS_REQUIRED = listOf("TB", "SZOCHO")
    private val CONTRIBUTIONS = CONTRIBUTIONS_REQUIRED + "SZJA"
    private const val HIPA_TAX = "tax"

    fun unit(kind: FilingKind): FigureUnit = if (kind == FilingKind.VAT_RETURN) FigureUnit.THOUSAND_HUF else FigureUnit.HUF

    fun isKnown(
        kind: FilingKind,
        key: String,
    ): Boolean =
        when (kind) {
            FilingKind.VAT_RETURN -> VAT_KEY.matches(key)
            FilingKind.CONTRIBUTIONS_2658 -> key in CONTRIBUTIONS
            FilingKind.HIPA -> key == HIPA_TAX
        }

    /** A payable, a claim or a total: never negative. */
    fun isNonNegative(
        kind: FilingKind,
        key: String,
    ): Boolean = kind != FilingKind.VAT_RETURN || key in VAT_ALWAYS

    /** How to write the keys in an error message. */
    fun describeKeys(kind: FilingKind): String =
        when (kind) {
            FilingKind.VAT_RETURN -> "01.base … 86.tax"
            FilingKind.CONTRIBUTIONS_2658 -> CONTRIBUTIONS.joinToString()
            FilingKind.HIPA -> HIPA_TAX
        }

    /** The app's figures for [filing]: the non-zero ones, and the always-needed ones even when zero. */
    fun app(
        filing: Filing,
        json: Json,
    ): Map<String, BigDecimal> =
        when (filing.kind) {
            FilingKind.VAT_RETURN -> {
                filing.result["vat"]
                    ?.let { json.mapper.convertValue(it, VatResultSnapshot::class.java).toEngine() }
                    ?.let { vat ->
                        val rows =
                            vat.rows.values
                                .flatMap { row ->
                                    listOfNotNull(
                                        // Thousand forints, as the return and the accountant's figures have them.
                                        if (!row.base.isZero) "${row.code}.base" to row.base.amountInUnitsOf(Forint.THOUSAND) else null,
                                        if (!row.tax.isZero) "${row.code}.tax" to row.tax.amountInUnitsOf(Forint.THOUSAND) else null,
                                    )
                                }.toMap()
                        VAT_ALWAYS.associateWith { rows[it] ?: BigDecimal.ZERO } + rows
                    }.orEmpty()
            }

            FilingKind.CONTRIBUTIONS_2658 -> {
                filing.result["quarter"]
                    ?.let { json.mapper.convertValue(it, QuarterSnapshot::class.java).toEngine() }
                    ?.let { q ->
                        mapOf(
                            "TB" to q.socialSecurity.amount,
                            "SZOCHO" to q.socialContributionTax.amount,
                            "SZJA" to q.personalIncomeTaxAdvance.amount,
                        )
                    }.orEmpty()
            }

            FilingKind.HIPA -> {
                filing.result["hipa"]
                    ?.let { json.mapper.convertValue(it, HipaSnapshot::class.java).toEngine() }
                    ?.let {
                        mapOf(HIPA_TAX to it.tax.amount)
                    }.orEmpty()
            }
        }

    /**
     * Turns Claude's reading into figures for the filing's period. A wrong document, form or period
     * keeps every figure out (applied false); an unreadable or malformed amount keeps out only its
     * figure. A 2658 total is the sum of its three EV sheets, and only when all three are read.
     */
    fun fromReading(
        kind: FilingKind,
        read: ReadReturn,
        periodStart: LocalDate,
        periodEnd: LocalDate,
    ): ReturnReading {
        val collector = FigureCollector(kind)
        val start = collector.date(read.periodStart, "periodStart")
        val end = collector.date(read.periodEnd, "periodEnd")
        val blocking = mismatches(kind, read, start to end, periodStart to periodEnd)
        when (kind) {
            FilingKind.VAT_RETURN -> collector.vatRows(read.vatRows.take(MAX_READ_ROWS))
            FilingKind.CONTRIBUTIONS_2658 -> collector.contributionMonths(read.contributionMonths.take(MAX_READ_ROWS))
            FilingKind.HIPA -> collector.put(HIPA_TAX, read.localBusinessTax)
        }
        if (read.unreadable.isNotEmpty()) {
            collector.problems +=
                Catalog.text(
                    "shadow.reading.unreadable",
                    "fields" to read.unreadable.take(MAX_READ_ROWS).joinToString { it.take(QUOTE_LENGTH) },
                )
        }
        return ReturnReading(
            formCode = read.formCode?.take(SHORT_QUOTE_LENGTH),
            periodStart = start,
            periodEnd = end,
            submissionRef =
                read.submissionRef
                    ?.trim()
                    ?.take(MAX_REF)
                    ?.ifEmpty { null },
            figures = collector.figures,
            problems = blocking + collector.problems,
            applied = blocking.isEmpty(),
        )
    }

    /** Why the reading is of another document, form or period than the filing's; empty when it is the filing's. */
    private fun mismatches(
        kind: FilingKind,
        read: ReadReturn,
        readPeriod: Pair<LocalDate?, LocalDate?>,
        period: Pair<LocalDate, LocalDate>,
    ): List<Text> =
        buildList {
            if (!read.isTaxReturn) add(Catalog.text("shadow.reading.notReturn", "documentKind" to read.documentKind))
            read.formCode?.trim()?.takeIf { it.isNotEmpty() && !formMatches(kind, it) }?.let {
                add(Catalog.text("shadow.reading.wrongForm", "formCode" to it, "kind" to kind))
            }
            val (start, end) = readPeriod
            if ((start ?: period.first) != period.first || (end ?: period.second) != period.second) {
                add(
                    Catalog.text(
                        "shadow.reading.wrongPeriod",
                        "readStart" to start,
                        "readEnd" to end,
                        "periodStart" to period.first,
                        "periodEnd" to period.second,
                    ),
                )
            }
        }

    private fun formMatches(
        kind: FilingKind,
        formCode: String,
    ): Boolean =
        when (kind) {
            FilingKind.VAT_RETURN -> formCode.endsWith("65")
            FilingKind.CONTRIBUTIONS_2658 -> formCode.endsWith("58")
            FilingKind.HIPA -> formCode.contains("HIPA", ignoreCase = true)
        }

    /** One reading's figures, and the problems met while taking them: an amount or date that does not read keeps out only itself. */
    private class FigureCollector(
        private val kind: FilingKind,
    ) {
        val figures = mutableMapOf<String, BigDecimal>()
        val problems = mutableListOf<Text>()

        fun date(
            raw: String?,
            field: String,
        ): LocalDate? {
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return try {
                LocalDate.parse(text)
            } catch (_: DateTimeParseException) {
                problems += Catalog.text("shadow.reading.badDate", "field" to field, "value" to text.take(SHORT_QUOTE_LENGTH))
                null
            }
        }

        fun put(
            key: String,
            raw: String?,
        ) {
            val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val value =
                text.toBigDecimalOrNull()?.takeIf {
                    it.stripTrailingZeros().scale() <= 0 &&
                        (it.signum() >= 0 || !isNonNegative(kind, key))
                }
            when {
                value == null -> problems += Catalog.text("shadow.reading.badAmount", "figure" to key, "value" to text.take(QUOTE_LENGTH))
                key in figures -> problems += Catalog.text("shadow.reading.duplicate", "figure" to key)
                else -> figures[key] = value.setScale(0)
            }
        }

        fun vatRows(rows: List<VatRowRead>) {
            rows.forEach { row ->
                val code = row.row?.trim()?.padStart(2, '0')
                if (code == null || !VAT_KEY.matches("$code.tax")) {
                    problems += Catalog.text("shadow.reading.unknownRow", "row" to row.row?.take(ROW_QUOTE_LENGTH))
                    return@forEach
                }
                put("$code.base", row.base)
                put("$code.tax", row.tax)
            }
        }

        /** A 2658 total is the sum of its three EV sheets, and only when all three are read. */
        fun contributionMonths(months: List<ContributionMonthRead>) {
            if (months.isEmpty()) return
            for ((key, value) in listOf<Pair<String, (ContributionMonthRead) -> String?>>(
                "SZOCHO" to { it.socialContributionTax },
                "TB" to { it.socialSecurity },
            )) {
                val amounts =
                    months.map { m ->
                        value(m)?.trim()?.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 && it.stripTrailingZeros().scale() <= 0 }
                    }
                if (months.size != QUARTER_MONTHS || amounts.any { it == null }) {
                    problems += Catalog.text("shadow.reading.monthsIncomplete", "figure" to key, "sheets" to months.size)
                } else {
                    figures[key] = amounts.filterNotNull().fold(BigDecimal.ZERO, BigDecimal::add).setScale(0)
                }
            }
        }
    }

    const val MAX_REF = 64
    private const val MAX_READ_ROWS = 200
    private const val QUARTER_MONTHS = 3

    /** How much of a value Claude read is quoted back in a problem: a figure or field name, a date or form code, a row number. */
    private const val QUOTE_LENGTH = 40
    private const val SHORT_QUOTE_LENGTH = 20
    private const val ROW_QUOTE_LENGTH = 10

    /** The figures a recording must hold to compare [kind] against the app's [app] figures. */
    fun required(
        kind: FilingKind,
        app: Map<String, BigDecimal>,
    ): List<String> =
        when (kind) {
            FilingKind.VAT_RETURN -> (VAT_ALWAYS + app.filterValues { it.signum() != 0 }.keys).distinct().sorted()
            FilingKind.CONTRIBUTIONS_2658 -> CONTRIBUTIONS_REQUIRED
            FilingKind.HIPA -> listOf(HIPA_TAX)
        }
}
