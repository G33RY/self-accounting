package hu.gergoimre.selfaccounting.core.money

import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * How owner-facing texts write numbers and amounts: the one rule for every catalog, the same way
 * the web app shows them (frontend/src/lib/format.ts), so an alert reads like the screen beside it.
 *
 * - English: "HUF 36,000", "−HUF 2,699", "EUR 1,234.50", "12,345 HUF thousand".
 * - Hungarian: "36 000 Ft", "−2 699 Ft", "1 234,50 EUR", "12 345 e Ft".
 *
 * Negative numbers take the minus sign U+2212; Hungarian groups digits with a no-break space, and a
 * unit is held to its number by one. Nothing is rounded: forints show no decimals when whole and
 * every decimal they have otherwise (an invoice check about a fraction must still show it); other
 * currencies show at least two.
 *
 * A catalog placeholder picks the form with a `#format` suffix ([FORMAT]):
 * `{name#num}` a plain number, `{name#huf}` forints, `{name#thousandHuf}` thousand forints and
 * `{name#money:currencyParam}` an amount in the currency held by the parameter `currencyParam`.
 */
object MoneyText {
    /** The `#format` part of a placeholder, without its group: append it after the name's group. */
    const val FORMAT = """#(?:num|huf|thousandHuf|money:[A-Za-z][A-Za-z0-9_]*)"""

    private const val MONEY_PREFIX = "#money:"
    private const val MINUS = '\u2212'
    private const val NO_BREAK_SPACE = '\u00A0'
    private const val HUF = "HUF"
    private const val OTHER_CURRENCY_DECIMALS = 2
    private val CURRENCY_CODE = Regex("[A-Z]{3}")

    /** The parameter a `#money:currencyParam` format reads its currency from; null for any other format. */
    fun currencyParam(format: String): String? = format.takeIf { it.startsWith(MONEY_PREFIX) }?.removePrefix(MONEY_PREFIX)

    /**
     * [value] written by [format] in [locale]'s language; [param] reads another parameter (the
     * currency of `#money:`). A value that is not a plain decimal is shown as it is.
     */
    fun format(
        format: String,
        value: String,
        locale: Locale,
        param: (String) -> String?,
    ): String {
        val amount = value.trim().toBigDecimalOrNull() ?: return value
        return when (format) {
            "#num" -> number(amount, locale, minimumDecimals = 0)
            "#huf" -> money(amount, HUF, locale)
            "#thousandHuf" -> thousandForints(amount, locale)
            else -> money(amount, currencyParam(format)?.let(param).orEmpty().trim(), locale)
        }
    }

    /** "HUF 36,000" / "36 000 Ft"; "EUR 1,234.50" / "1 234,50 EUR". */
    fun money(
        amount: BigDecimal,
        currency: String,
        locale: Locale,
    ): String {
        val forints = currency.isEmpty() || currency == HUF
        val figure = number(amount.abs(), locale, minimumDecimals = if (forints) 0 else OTHER_CURRENCY_DECIMALS)
        val sign = if (amount.signum() < 0) MINUS.toString() else ""
        val code = if (forints) HUF else currency
        return when {
            hungarian(locale) -> "$sign$figure$NO_BREAK_SPACE${if (forints) "Ft" else code}"

            CURRENCY_CODE.matches(code) -> "$sign$code$NO_BREAK_SPACE$figure"

            // Not an ISO code (a typo on an invoice): the number first and the code as written, as the screens do.
            else -> "$sign$figure $code"
        }
    }

    /** "12,345 HUF thousand" / "12 345 e Ft", as the app's VAT return rows read. */
    fun thousandForints(
        amount: BigDecimal,
        locale: Locale,
    ): String = number(amount, locale, minimumDecimals = 0) + NO_BREAK_SPACE + if (hungarian(locale)) "e Ft" else "HUF thousand"

    /** A plain number with the language's grouping and decimal mark, every decimal it has: 39,690.5 / 39 690,5. */
    fun number(
        amount: BigDecimal,
        locale: Locale,
        minimumDecimals: Int,
    ): String {
        val symbols =
            DecimalFormatSymbols(Locale.ROOT).apply {
                groupingSeparator = if (hungarian(locale)) NO_BREAK_SPACE else ','
                decimalSeparator = if (hungarian(locale)) ',' else '.'
                minusSign = MINUS
            }
        val decimals = amount.stripTrailingZeros().scale().coerceAtLeast(0)
        return DecimalFormat("#,##0", symbols)
            .apply {
                minimumFractionDigits = minimumDecimals
                maximumFractionDigits = maxOf(decimals, minimumDecimals)
                isParseBigDecimal = true
            }.format(amount)
    }

    private fun hungarian(locale: Locale): Boolean = locale.language == "hu"
}
