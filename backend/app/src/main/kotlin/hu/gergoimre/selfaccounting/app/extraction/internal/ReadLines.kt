package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedVatLine
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.ReadingIssues
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.vat.RateVatShares
import java.math.BigDecimal

/**
 * The lines of a reading: every item as printed, checked against the printed VAT summary one rate (or
 * rate label) at a time. Items that print no VAT of their own take their share of the rate's summary VAT
 * (core [RateVatShares], as NAV's lines do), and a gross not printed is net plus VAT. Items that do not
 * match the summary are kept as read and raise [ReadingIssues.LINES_DISAGREE_WITH_VAT_SUMMARY]: nothing
 * is guessed, the owner looks. A reading without a summary is taken as printed.
 */
internal object ReadLines {
    class Result(
        val lines: List<InvoiceLine>,
        val issues: List<Issue>,
    )

    fun of(
        items: List<ExtractedVatLine>,
        summary: List<ExtractedVatLine>,
        currency: String?,
        decimal: (String?) -> BigDecimal?,
    ): Result {
        val read =
            items.mapIndexed { i, l ->
                InvoiceLine(
                    lineNo = i + 1,
                    description = (l.description ?: l.label)?.trim()?.takeIf { it.isNotEmpty() },
                    vatRate = decimal(l.ratePercent)?.movePointLeft(2),
                    netAmount = decimal(l.net),
                    vatAmount = decimal(l.vat),
                    grossAmount = decimal(l.gross),
                    netHuf = null,
                    vatHuf = null,
                    vatTreatment = null,
                    deductibleShare = BigDecimal.ONE,
                    taxPoint = null,
                )
            }
        if (summary.isEmpty()) return Result(read, emptyList())
        val rows = summary.map { Row(key(decimal(it.ratePercent)?.movePointLeft(2), it.label), decimal(it.net), decimal(it.vat)) }
        val byKey = read.groupBy { key(it.vatRate, items[it.lineNo - 1].label) }
        val shares = mutableMapOf<Int, BigDecimal>()
        val issues = mutableListOf<Issue>()
        for (k in (byKey.keys + rows.map { it.key }).distinct()) {
            when (val check = check(k, byKey[k].orEmpty(), rows.filter { it.key == k })) {
                is Check.Matches -> shares += check.shares
                is Check.Disagrees -> issues += disagreement(k, check, currency)
            }
        }
        val lines =
            read.map { line ->
                val vat = line.vatAmount ?: shares[line.lineNo]
                line.copy(vatAmount = vat, grossAmount = line.grossAmount ?: vat?.let { v -> line.netAmount?.plus(v) })
            }
        return Result(lines, issues)
    }

    /** A rate as a fraction, or a rate label (AAM, TAM, …) when the line prints no percentage. */
    private data class Key(
        val rate: BigDecimal?,
        val label: String?,
    )

    private fun key(
        rate: BigDecimal?,
        label: String?,
    ) = if (rate != null) Key(rate.stripTrailingZeros(), null) else Key(null, label?.trim()?.uppercase()?.takeIf { it.isNotEmpty() })

    private class Row(
        val key: Key,
        val net: BigDecimal?,
        val vat: BigDecimal?,
    )

    private sealed interface Check {
        /** The items match; [shares]: the VAT of each item that printed none, by line number. */
        class Matches(
            val shares: Map<Int, BigDecimal>,
        ) : Check

        /** The items' and the summary's net and VAT, null where one side lacks it. */
        class Disagrees(
            val linesNet: BigDecimal?,
            val linesVat: BigDecimal?,
            val summaryNet: BigDecimal?,
            val summaryVat: BigDecimal?,
        ) : Check
    }

    private fun check(
        key: Key,
        lines: List<InvoiceLine>,
        rows: List<Row>,
    ): Check {
        val linesNet = lines.sumOrNull { it.netAmount }
        val summaryNet = rows.sumOrNull { it.net }
        val summaryVat = rows.sumOrNull { it.vat }
        val comparable = lines.isNotEmpty() && rows.isNotEmpty()
        val netsAgree = linesNet != null && summaryNet != null && RateVatShares.netsAgree(linesNet, summaryNet)
        val shares = if (comparable && netsAgree) vatShares(key.rate, lines, summaryVat) else null
        return shares?.let(Check::Matches) ?: Check.Disagrees(linesNet, lines.sumOrNull { it.vatAmount }, summaryNet, summaryVat)
    }

    /**
     * The VAT of each of [lines] (one rate, nets matching the summary) that prints none, by line number: empty
     * when every line prints its own; null when the lines' VAT cannot be squared with the summary's [summaryVat].
     */
    private fun vatShares(
        rate: BigDecimal?,
        lines: List<InvoiceLine>,
        summaryVat: BigDecimal?,
    ): Map<Int, BigDecimal>? {
        val (printed, unprinted) = lines.partition { it.vatAmount != null }
        val printedVat = printed.sumOf { checkNotNull(it.vatAmount) }
        if (unprinted.isEmpty()) {
            // Each item's VAT may be rounded on its own: one unit per item.
            val rounding = RateVatShares.TOLERANCE * lines.size.toBigDecimal()
            return emptyMap<Int, BigDecimal>().takeIf { summaryVat == null || (printedVat - summaryVat).abs() <= rounding }
        }
        if (rate == null || summaryVat == null) return null
        val shares = RateVatShares.allocate(summaryVat - printedVat, unprinted.associate { it.lineNo to checkNotNull(it.netAmount) })
        return shares?.takeIf { unprinted.all { RateVatShares.plausible(shares.getValue(it.lineNo), checkNotNull(it.netAmount), rate) } }
    }

    private fun disagreement(
        key: Key,
        check: Check.Disagrees,
        currency: String?,
    ): Issue {
        val rate = key.rate?.let { "${it.movePointRight(2).stripTrailingZeros().toPlainString()}%" } ?: key.label ?: "–"
        val amounts = listOf(check.linesNet, check.linesVat, check.summaryNet, check.summaryVat)
        if (currency == null || amounts.any { it == null }) {
            return issue(ReadingIssues.LINES_DISAGREE_WITH_VAT_SUMMARY, blocking = false, "rate" to rate, variant = "missing")
        }
        return issue(
            ReadingIssues.LINES_DISAGREE_WITH_VAT_SUMMARY,
            blocking = false,
            "rate" to rate,
            "linesNet" to check.linesNet,
            "linesVat" to check.linesVat,
            "summaryNet" to check.summaryNet,
            "summaryVat" to check.summaryVat,
            "currency" to currency,
        )
    }

    private fun <T> List<T>.sumOrNull(amount: (T) -> BigDecimal?): BigDecimal? =
        if (any { amount(it) == null }) null else fold(BigDecimal.ZERO) { sum, item -> sum + checkNotNull(amount(item)) }
}
