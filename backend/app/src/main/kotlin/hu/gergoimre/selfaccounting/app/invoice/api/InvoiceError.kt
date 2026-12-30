package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The invoice module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class InvoiceError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    BAD_CAPITAL_ASSET("error.invoice.badCapitalAsset", 400),
    BAD_CURRENCY("error.invoice.badCurrency", 400),
    BAD_DEDUCTIBLE_SHARE("error.invoice.badDeductibleShare", 400),
    BAD_FX_RATE_SOURCE("error.invoice.badFxRateSource", 400),
    BAD_SOLD_ASSET("error.invoice.badSoldAsset", 400),
    BLOCKING_CHECKS("error.invoice.blockingChecks", 409),
    BY_HAND_FILING_DOCUMENT("error.invoice.byHandFilingDocument", 409),
    CANCELLED("error.invoice.cancelled", 409),
    CASH_ABOVE_OPEN("error.invoice.cashAboveOpen", 400),
    CASH_BEFORE_ISSUE("error.invoice.cashBeforeIssue", 409),
    CASH_CURRENCY("error.invoice.cashCurrency", 400),
    CASH_DATE_FUTURE("error.invoice.cashDateFuture", 400),
    CASH_NOT_COUNTABLE("error.invoice.cashNotCountable", 409),
    CASH_NOT_POSITIVE("error.invoice.cashNotPositive", 400),
    CASH_NOT_SALE("error.invoice.cashNotSale", 400),
    CASH_PAYMENT_NOT_FOUND("error.invoice.cashPaymentNotFound", 404),
    CONFIRM_VIA_ACTION("error.invoice.confirmViaAction", 400),
    DUPLICATE("error.invoice.duplicate", 400),
    NAV_CORRECTION_NEEDS_REASON("error.invoice.navCorrectionNeedsReason", 400),
    NAV_VALUE_KEPT("error.invoice.navValueKept", 400),
    NOT_FOUND("error.invoice.notFound", 404),
    OVERRIDE_NEEDS_REASON("error.invoice.overrideNeedsReason", 400),
    PARTNER_NEEDS_REASON("error.invoice.partnerNeedsReason", 400),
    PARTNER_NOT_FOUND("error.invoice.partnerNotFound", 400),
    UNKNOWN_FIELD("error.invoice.unknownField", 400),
}
