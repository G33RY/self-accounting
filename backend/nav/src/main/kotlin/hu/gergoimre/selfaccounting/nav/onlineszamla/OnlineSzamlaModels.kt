package hu.gergoimre.selfaccounting.nav.onlineszamla

import hu.gergoimre.selfaccounting.nav.common.NavCredentials
import hu.gergoimre.selfaccounting.nav.common.NavHttpConfig
import hu.gergoimre.selfaccounting.nav.common.NavSoftware
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import java.time.LocalDate

data class OnlineSzamlaConfig(
    /** Up to and including `/invoiceService/v3`, e.g. [TEST_BASE_URL]. */
    val baseUrl: URI,
    val credentials: NavCredentials,
    val software: NavSoftware,
    val http: NavHttpConfig = NavHttpConfig(),
) {
    companion object {
        val TEST_BASE_URL: URI = URI("https://api-test.onlineszamla.nav.gov.hu/invoiceService/v3")
        val PRODUCTION_BASE_URL: URI = URI("https://api.onlineszamla.nav.gov.hu/invoiceService/v3")
    }
}

/** A decoded data-reporting token: single use, valid for a few minutes. [toString] hides the token. */
class ExchangeToken(
    val token: String,
    val validFrom: Instant,
    val validTo: Instant,
) {
    override fun toString(): String = "ExchangeToken(validFrom=$validFrom, validTo=$validTo, token=<redacted>)"
}

/** One invoice to report in a manageInvoice call; its index is its position in the list, from 1. */
class InvoiceSubmission(
    val operation: InvoiceOperation,
    val invoiceData: ByteArray,
)

enum class InvoiceProcessingStatus {
    RECEIVED,
    PROCESSING,
    SAVED,
    DONE,
    ABORTED,
    ;

    /** DONE (accepted, possibly with warnings) and ABORTED (rejected) do not change any more. */
    val isFinal: Boolean get() = this == DONE || this == ABORTED
}

data class ProcessingResult(
    val index: Int,
    val batchIndex: Int?,
    val status: InvoiceProcessingStatus,
    val technicalMessages: List<NavValidationMessage>,
    val businessMessages: List<NavValidationMessage>,
    val compressedContent: Boolean,
)

data class TransactionStatus(
    val transactionId: String,
    val originalRequestVersion: String?,
    val results: List<ProcessingResult>,
) {
    val isFinal: Boolean get() = results.isNotEmpty() && results.all { it.status.isFinal }
}

/** One row of queryInvoiceDigest: enough to decide whether to fetch the full invoice. */
data class InvoiceDigest(
    val invoiceNumber: String,
    val batchIndex: Int?,
    val operation: InvoiceOperation,
    val category: InvoiceCategory,
    val issueDate: LocalDate,
    val supplierTaxNumber: String,
    val supplierGroupMemberTaxNumber: String?,
    val supplierName: String,
    val customerTaxNumber: String?,
    val customerGroupMemberTaxNumber: String?,
    val customerName: String?,
    val paymentMethod: PaymentMethod?,
    val paymentDate: LocalDate?,
    val appearance: InvoiceAppearance?,
    val source: String?,
    val deliveryDate: LocalDate?,
    val currency: String?,
    val netAmount: BigDecimal?,
    val netAmountHuf: BigDecimal?,
    val vatAmount: BigDecimal?,
    val vatAmountHuf: BigDecimal?,
    val transactionId: String?,
    val index: Int?,
    val originalInvoiceNumber: String?,
    val modificationIndex: Int?,
    val insertedAt: Instant,
    val completenessIndicator: Boolean?,
)

data class Page<T>(
    val currentPage: Int,
    val availablePage: Int,
    val items: List<T>,
)

/** queryInvoiceData's answer: the projected invoice(s), the raw InvoiceData XML (for archiving) and NAV's audit data. */
class QueriedInvoiceData(
    val invoices: List<NavInvoice>,
    val invoiceDataXml: ByteArray,
    val audit: AuditData?,
) {
    /** The invoice of an ordinary (non-batch) data report. */
    fun single(): NavInvoice = invoices.singleOrNull() ?: throw InvoiceDataException("expected one invoice, got ${invoices.size}")
}

/** One element of a modification chain (the base invoice, its modifications and stornos). */
data class InvoiceChainElement(
    val invoiceNumber: String,
    val batchIndex: Int?,
    val operation: InvoiceOperation,
    val supplierTaxNumber: String,
    val customerTaxNumber: String?,
    val insertedAt: Instant,
    val originalRequestVersion: String?,
    val originalInvoiceNumber: String?,
    val modifyWithoutMaster: Boolean?,
    val modificationTimestamp: Instant?,
    val modificationIndex: Int?,
    val maxLineNumber: Int?,
)

enum class TaxpayerIncorporation { ORGANIZATION, SELF_EMPLOYED, TAXABLE_PERSON }

data class TaxpayerAddress(
    val type: String,
    val address: Address,
)

data class TaxpayerInfo(
    val taxNumber: String,
    /** False when NAV says the tax number is not valid; null when NAV did not answer the question. */
    val valid: Boolean?,
    val infoDate: Instant?,
    val name: String?,
    val shortName: String?,
    val taxNumberDetail: HuTaxNumber?,
    val incorporation: TaxpayerIncorporation?,
    val vatGroupMembership: String?,
    val addresses: List<TaxpayerAddress>,
)
