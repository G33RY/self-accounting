package hu.gergoimre.selfaccounting.app.settings.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The settings module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class SettingsError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    MANAGED_FROM_FROM_ENV("error.settings.managedFromFromEnv", 409),
    MANAGED_FROM_NOT_MONTH_START("error.settings.managedFromNotMonthStart", 400),
    OPENING_VAT_CARRY_FORWARD("error.settings.openingVatCarryForward", 400),
    OWN_TAX_NUMBER_CHECK_DIGIT("error.settings.ownTaxNumberCheckDigit", 400),
    OWN_TAX_NUMBER_FROM_ENV("error.settings.ownTaxNumberFromEnv", 409),
    OWN_TAX_NUMBER_INVALID("error.settings.ownTaxNumberInvalid", 400),
    UNKNOWN_LANGUAGE("error.settings.unknownLanguage", 400),
}
