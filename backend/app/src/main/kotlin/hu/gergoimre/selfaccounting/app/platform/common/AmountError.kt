package hu.gergoimre.selfaccounting.app.platform.common

import hu.gergoimre.platform.core.error.ErrorType
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.money.Forint

/** Errors of an amount a request sends. */
enum class AmountError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    NOT_HUF("error.amount.notHuf", 400),
}

/**
 * A forint amount a request sends (`amountHuf`, `explainedNetHuf`, …): Money in HUF, else 400
 * [AmountError.NOT_HUF] naming the [field].
 */
fun Money.requireHuf(field: String): Money =
    if (currency == Forint.HUF) this else throw AmountError.NOT_HUF.exception("field" to field, "currency" to currency.code)
