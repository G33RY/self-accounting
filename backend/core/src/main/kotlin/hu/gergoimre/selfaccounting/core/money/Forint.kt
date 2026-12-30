package hu.gergoimre.selfaccounting.core.money

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Forint amounts: the currency of every tax figure. Amounts stay at full precision while computing
 * and are rounded only where the law says, with an explicit [Money.roundedTo] or [Money.roundedToStep]
 * and rounding mode; never with `scaledToCurrency`, whose two ISO digits and HALF_EVEN are not law.
 */
object Forint {
    val HUF: CurrencyCode = CurrencyCode.HUF
    val ZERO: Money = Money.zero(HUF)

    /** The '65 VAT return main sheet is filed in thousand forints (2665 kitöltési útmutató). */
    val THOUSAND: BigDecimal = BigDecimal(1000)

    fun of(amount: BigDecimal): Money = Money(amount, HUF)

    fun of(amount: Long): Money = Money(BigDecimal.valueOf(amount), HUF)
}

/** The figure of a forint amount, for a column or document that holds forints; any other currency fails. */
fun Money.forintAmount(): BigDecimal = requireCurrency(Forint.HUF).amount

/** Whole forints, half up: the general rounding of amounts payable. */
fun Money.toWholeForint(): Money = requireCurrency(Forint.HUF).roundedTo(0, RoundingMode.HALF_UP)

/** Whole thousand forints, half up (500 Ft rounds up), as the '65 return main sheet is filled; still in forints. */
fun Money.toWholeThousandForint(): Money = requireCurrency(Forint.HUF).roundedToStep(Forint.THOUSAND, RoundingMode.HALF_UP)
