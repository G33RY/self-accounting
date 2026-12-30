package hu.gergoimre.selfaccounting.app.bank.api

import hu.gergoimre.platform.core.error.ErrorType

/**
 * The bank module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend and Telegram match on the code.
 */
enum class BankError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    BANK_ACCOUNT_NOT_FOUND("error.bankAccount.notFound", 404),
    BANK_IMPORT_NOT_UTF8("error.bankImport.notUtf8", 400),
    BANK_IMPORT_UNSUPPORTED_BANK("error.bankImport.unsupportedBank", 400),
    BANK_TRANSACTION_EXPLANATION_PAIR("error.bankTransaction.explanationPair", 400),
    BANK_TRANSACTION_NOT_FOUND("error.bankTransaction.notFound", 404),
    BANK_TRANSACTION_REVENUE_MUST_BE_CREDIT("error.bankTransaction.revenueMustBeCredit", 400),
    BANK_TRANSACTION_REVENUE_NEEDS_OUTBOUND_INVOICE("error.bankTransaction.revenueNeedsOutboundInvoice", 400),
    BANK_TRANSACTION_TAX_TYPE_REQUIRED("error.bankTransaction.taxTypeRequired", 400),
    INVOICE_NOT_FOUND("error.invoice.notFound", 400),
    PARTNER_NOT_FOUND("error.invoice.partnerNotFound", 400),
}
