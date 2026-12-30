package hu.gergoimre.selfaccounting.core.vat

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The VAT of an invoice's lines that print none of their own, one VAT rate at a time: they share what the
 * rate's summary VAT leaves after the lines that print theirs. One line takes it exactly, several in
 * proportion to their signed net, rounded half-up to 2 decimals with the residual on the line of the
 * largest |net| (ties: the lowest line number), so the lines sum to the summary exactly. NAV checks a
 * rate's summary VAT against net × rate (Online Számla spec v3.0 EN p.165, ID 890 p.353), so the summary
 * is the invoice's VAT of that rate; a line need not print its own (XSD lineVatData minOccurs="0", p.141).
 * The rule for NAV's lines and for the lines read from a document alike.
 */
object RateVatShares {
    /** Line nets may differ from the summary net by one unit (NAV's rounding tolerance, spec EN p.219). */
    val TOLERANCE: BigDecimal = BigDecimal.ONE
    private const val SCALE = 2

    /** The lines' net matches the summary's within [TOLERANCE]. */
    fun netsAgree(
        linesNet: BigDecimal,
        summaryNet: BigDecimal,
    ): Boolean = (linesNet - summaryNet).abs() <= TOLERANCE

    /** [rest] shared over the lines' [nets] (by line number); null when the nets sum to zero and there is VAT to place. */
    fun allocate(
        rest: BigDecimal,
        nets: Map<Int, BigDecimal>,
    ): Map<Int, BigDecimal>? {
        if (rest.signum() == 0) return nets.mapValues { BigDecimal.ZERO }
        if (nets.size == 1) return mapOf(nets.keys.single() to rest)
        val total = nets.values.fold(BigDecimal.ZERO, BigDecimal::add)
        if (total.signum() == 0) return null
        val rounded = nets.mapValues { (_, net) -> (rest * net).divide(total, SCALE, RoundingMode.HALF_UP) }
        val residual = rest - rounded.values.fold(BigDecimal.ZERO, BigDecimal::add)
        val taker =
            nets.entries
                .sortedWith(
                    compareByDescending<Map.Entry<Int, BigDecimal>> { it.value.abs() }.thenBy { it.key },
                ).first()
                .key
        return rounded + (taker to rounded.getValue(taker) + residual)
    }

    /** A share has its line's sign and is at most |net| × rate plus [TOLERANCE]. */
    fun plausible(
        vat: BigDecimal,
        net: BigDecimal,
        rate: BigDecimal,
    ): Boolean {
        val sameSign = vat.signum() == 0 || vat.signum() == net.signum()
        return sameSign && vat.abs() <= net.abs() * rate + TOLERANCE
    }
}
