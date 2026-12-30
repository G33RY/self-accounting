package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.vat.RateVatShares
import hu.gergoimre.selfaccounting.nav.onlineszamla.LineAmounts
import hu.gergoimre.selfaccounting.nav.onlineszamla.NavInvoice
import hu.gergoimre.selfaccounting.nav.onlineszamla.VatRate
import hu.gergoimre.selfaccounting.nav.onlineszamla.VatRateSummary
import java.math.BigDecimal

/**
 * The VAT of NAV invoice lines that report none (`lineVatData`, XSD minOccurs="0", spec v3.0 EN p.141):
 * per percentage rate, core's [RateVatShares] of the rate's `summaryByVatRate` (EN p.165), the forint
 * VAT split the same way from `vatRateVatAmountHUF`. Anything that cannot be split so is a blocking
 * issue on the invoice, never an exception: one bad invoice must not stop the NAV window.
 */
internal object SummaryVatSplit {
    data class Vat(
        val amount: BigDecimal,
        val huf: BigDecimal,
    )

    /** [byLine]: the derived VAT of each line that reported none, by NAV line number; [issues] block the invoice. */
    data class Result(
        val byLine: Map<Int, Vat>,
        val issues: List<Issue>,
    )

    private class Line(
        val number: Int,
        val net: BigDecimal,
        val netHuf: BigDecimal,
        val vat: BigDecimal?,
        val vatHuf: BigDecimal?,
    )

    fun of(nav: NavInvoice): Result {
        val byRate =
            nav.lines
                .mapNotNull { line ->
                    val amounts = line.amounts as? LineAmounts.Normal ?: return@mapNotNull null
                    val rate = amounts.vatRate as? VatRate.Percentage ?: return@mapNotNull null
                    rate.rate.stripTrailingZeros() to
                        Line(line.lineNumber, amounts.netAmount, amounts.netAmountHuf, amounts.vatAmount, amounts.vatAmountHuf)
                }.groupBy({ it.first }, { it.second })
        val byLine = mutableMapOf<Int, Vat>()
        val issues = mutableListOf<Issue>()
        for ((rate, lines) in byRate) {
            if (lines.none { it.vat == null }) continue
            val summaries = nav.summary.byVatRate.filter { (it.vatRate as? VatRate.Percentage)?.rate?.compareTo(rate) == 0 }
            val ref = listOf<Pair<String, Any?>>("number" to nav.invoiceNumber, "rate" to rate.movePointRight(2).toPlainString())
            when (val split = split(rate, lines, summaries.takeIf { it.isNotEmpty() })) {
                is Split.Done -> byLine += split.byLine
                is Split.Blocked -> issues += issue(split.code, blocking = true, ref + split.params)
            }
        }
        return Result(byLine, issues)
    }

    private sealed interface Split {
        data class Done(
            val byLine: Map<Int, Vat>,
        ) : Split

        data class Blocked(
            val code: String,
            val params: List<Pair<String, Any?>> = emptyList(),
        ) : Split
    }

    private fun split(
        rate: BigDecimal,
        lines: List<Line>,
        summaries: List<VatRateSummary>?,
    ): Split {
        summaries ?: return Split.Blocked("NAV_VAT_SUMMARY_MISSING")
        val summaryNet = summaries.sumOf { it.netAmount }
        val linesNet = lines.sumOf { it.net }
        if (!RateVatShares.netsAgree(linesNet, summaryNet)) {
            return Split.Blocked(
                "NAV_LINES_DISAGREE_WITH_SUMMARY",
                listOf("linesNet" to linesNet.toPlainString(), "summaryNet" to summaryNet.toPlainString()),
            )
        }
        val (linked, unlinked) = lines.partition { it.vat != null }
        val amounts =
            RateVatShares.allocate(
                summaries.sumOf { it.vatAmount } - linked.sumOf { it.vat ?: BigDecimal.ZERO },
                unlinked.associate { it.number to it.net },
            )
        val hufs =
            RateVatShares.allocate(
                summaries.sumOf { it.vatAmountHuf } - linked.sumOf { it.vatHuf ?: BigDecimal.ZERO },
                // Shared by the invoice currency's net as well, so both splits put each line's VAT in the same proportion.
                unlinked.associate { it.number to it.net },
            )
        val plausible =
            amounts != null &&
                hufs != null &&
                unlinked.all { line ->
                    RateVatShares.plausible(amounts.getValue(line.number), line.net, rate) &&
                        RateVatShares.plausible(hufs.getValue(line.number), line.netHuf, rate)
                }
        return if (plausible) {
            Split.Done(unlinked.associate { it.number to Vat(amounts.getValue(it.number), hufs.getValue(it.number)) })
        } else {
            Split.Blocked("NAV_VAT_SPLIT_AMBIGUOUS")
        }
    }
}
