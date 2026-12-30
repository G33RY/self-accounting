package hu.gergoimre.selfaccounting.app.extraction.api

import java.math.BigDecimal

/**
 * What the model read from the document, exactly as printed. Amounts and dates are strings so a
 * misread value is rejected by the parser instead of silently rounded; nothing is inferred.
 */
data class ExtractedInvoice(
    val isInvoice: Boolean = false,
    val documentKind: String? = null,
    val supplierName: String? = null,
    val supplierCountry: String? = null,
    val supplierTaxNumber: String? = null,
    val supplierEuVatNumber: String? = null,
    val customerName: String? = null,
    val customerTaxNumbers: List<String> = emptyList(),
    val invoiceNumber: String? = null,
    val issueDate: String? = null,
    val deliveryDate: String? = null,
    val paymentDueDate: String? = null,
    val currency: String? = null,
    /** Every line item as printed, one entry per item. */
    val vatLines: List<ExtractedVatLine> = emptyList(),
    /** The VAT summary as printed, one entry per rate, to check the items against. */
    val vatSummary: List<ExtractedVatLine> = emptyList(),
    val totalNet: String? = null,
    val totalVat: String? = null,
    val totalGross: String? = null,
    val vatCharged: Boolean? = null,
    val goodsOrServices: String? = null,
    val reverseChargeText: String? = null,
    /** ONE_OFF, PERIODIC or PREPAYMENT (core BillingKind); null when the document does not tell. */
    val billingKind: String? = null,
    val billingPeriodStart: String? = null,
    val billingPeriodEnd: String? = null,
    /** Every line item with the period it bills, as printed on the line. */
    val linePeriods: List<ExtractedLinePeriod> = emptyList(),
    val paidDate: String? = null,
    val notes: String? = null,
    /** The model's confidence (0–1) per field it filled in, by the field names above. */
    val fieldConfidence: Map<String, BigDecimal> = emptyMap(),
    /** Fields printed on the document that the model could not read. */
    val unreadableFields: List<String> = emptyList(),
)

data class ExtractedVatLine(
    /** The item's description as printed; null in a VAT summary entry and in readings from before items were read one by one. */
    val description: String? = null,
    /** Percent as printed, e.g. "27"; null when the line shows no rate (exempt, reverse charge). */
    val ratePercent: String? = null,
    val net: String? = null,
    val vat: String? = null,
    val gross: String? = null,
    val label: String? = null,
)

/** One line item and the period it bills; null days when the line prints none. */
data class ExtractedLinePeriod(
    val description: String? = null,
    val amount: String? = null,
    val periodStart: String? = null,
    val periodEnd: String? = null,
)

/** Reads invoice fields from a PDF or image. */
interface InvoiceExtractor {
    val enabled: Boolean

    /**
     * [hint] is the owner's note for a re-reading (e.g. "the total is on page 2"). Throws
     * [ExtractionException] on a failure worth retrying (network, rate limit) or a malformed answer.
     */
    fun extract(
        bytes: ByteArray,
        mimeType: String,
        hint: String? = null,
    ): ExtractedInvoice
}

class ExtractionException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
