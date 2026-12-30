package hu.gergoimre.selfaccounting.core.money

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import java.math.BigDecimal

/** Short literals for tests: `bd("0.27")` for rates, `huf("1000")` and `money("12.50", "EUR")` for amounts. */
fun bd(value: String): BigDecimal = BigDecimal(value)

fun bd(value: Long): BigDecimal = BigDecimal.valueOf(value)

fun huf(value: String): Money = Money(BigDecimal(value), CurrencyCode.HUF)

fun huf(value: Long): Money = Money(BigDecimal.valueOf(value), CurrencyCode.HUF)

fun money(
    value: String,
    currency: String,
): Money = Money(BigDecimal(value), CurrencyCode.of(currency))
