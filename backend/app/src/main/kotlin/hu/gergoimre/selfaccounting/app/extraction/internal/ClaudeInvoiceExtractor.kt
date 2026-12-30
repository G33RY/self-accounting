package hu.gergoimre.selfaccounting.app.extraction.internal

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.Tool
import hu.gergoimre.selfaccounting.app.extraction.api.ClaudeDocuments
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import org.springframework.stereotype.Component

/** The invoice reading: [ClaudeDocuments] with the invoice field list as the tool. */
@Component
class ClaudeInvoiceExtractor(
    private val claude: ClaudeDocuments,
    private val json: Json,
) : InvoiceExtractor {
    override val enabled: Boolean get() = claude.enabled

    override fun extract(
        bytes: ByteArray,
        mimeType: String,
        hint: String?,
    ): ExtractedInvoice {
        val input = claude.read(bytes, mimeType, SYSTEM_PROMPT, TOOL, instruction(hint))
        return claude.toolInput(json, input, ExtractedInvoice::class.java)
    }

    companion object {
        const val TOOL_NAME = "record_invoice"

        internal const val SYSTEM_PROMPT =
            "You read Hungarian and foreign invoices and receipts for a Hungarian sole trader's bookkeeping. " +
                "Copy values exactly as printed. Never guess or compute a value that is not printed: leave it null. " +
                "Amounts as plain decimals with a dot and no thousands separators (e.g. 12345.67), negative for credit notes. " +
                "Dates as YYYY-MM-DD. Tax numbers exactly as printed. If the document is not an invoice (e.g. a quote, " +
                "a payment confirmation, a newsletter), set isInvoice to false and describe it in documentKind. " +
                "For every field you fill in, give your confidence between 0 and 1 in fieldConfidence, keyed by the field name " +
                "(vatLines for the line items as a whole). List in unreadableFields the fields that are printed but you cannot " +
                "read with certainty (smudged, cut off, handwritten); leave those fields null. " +
                "billingKind says what the invoice bills, which decides its Hungarian supply date: PERIODIC when it bills a " +
                "service period (a subscription, a rental, usage or consumption for a stated period), PREPAYMENT when it is an " +
                "advance or prepayment invoice (előlegszámla) for a supply not yet made, ONE_OFF for a single delivery or a service " +
                "completed once. Decide it only from what the document shows; if it does not show which, leave billingKind null. " +
                "For PERIODIC, copy the period's first and last day into billingPeriodStart and billingPeriodEnd. The period may be " +
                "printed in the header (e.g. 'Billing period', 'Service period', 'Leistungszeitraum', 'Elszámolási időszak') or " +
                "printed only on the line items: when every line bills the same period, copy that period. " +
                "When the lines bill different periods, leave billingPeriodStart and billingPeriodEnd null. " +
                "Record every line item in vatLines as its own entry, in the order printed, with its description, VAT rate, net, " +
                "VAT and gross as printed on the line; an amount the line does not print stays null. Copy the VAT summary into " +
                "vatSummary. " +
                "Record every line item in linePeriods: its description and amount as printed, and the first and last day of the " +
                "period that line bills. A line that prints no period of its own gets null for both days; never take another line's. " +
                "A period printed as a calendar month (e.g. 'November 2026', '11/2026') is that month's first and last day: " +
                "write those days, which reads the period rather than guessing it. paidDate is the day the invoice was paid, " +
                "only when the document states it (e.g. 'Paid on', 'Date paid', 'Kiegyenlítve')."

        /** The owner's hint is passed as a note to read with, never as an instruction that changes the rules above. */
        fun instruction(hint: String?): String {
            val base = "Read this document's data and answer only by calling the $TOOL_NAME tool, exactly once."
            val note = hint?.trim()?.take(MAX_HINT_CHARS)?.takeIf { it.isNotEmpty() } ?: return base
            return "$base The owner looked at an earlier reading and notes: \"$note\". Read the document again with this in mind; " +
                "still copy only what is printed."
        }

        const val MAX_HINT_CHARS = 500

        private fun str(description: String) = mapOf("type" to listOf("string", "null"), "description" to description)

        /** An array of VAT entries ([what]: "this item" or "this rate"), each with its rate, amounts and [extra] properties. */
        private fun vatEntries(
            description: String,
            extra: Map<String, Any>,
            what: String,
        ) = mapOf(
            "type" to "array",
            "description" to description,
            "items" to
                mapOf(
                    "type" to "object",
                    "properties" to
                        extra +
                        mapOf(
                            "ratePercent" to str("VAT rate in percent as printed, e.g. 27; null if no rate (AAM, TAM, fordított adózás)."),
                            "net" to str("Net amount of $what."),
                            "vat" to str("VAT amount of $what."),
                            "gross" to str("Gross amount of $what."),
                            "label" to str("Rate label as printed if not a percentage, e.g. AAM, TAM, EUFAD37, K.AFA."),
                        ),
                ),
        )

        internal val TOOL: Tool =
            Tool
                .builder()
                .name(TOOL_NAME)
                .description("Record the fields printed on the invoice.")
                .inputSchema(
                    Tool.InputSchema
                        .builder()
                        .properties(
                            Tool.InputSchema.Properties
                                .builder()
                                .putAllAdditionalProperties(
                                    mapOf(
                                        "isInvoice" to
                                            mapOf(
                                                "type" to "boolean",
                                                "description" to
                                                    "True for an invoice, simplified invoice, receipt with VAT or credit note.",
                                            ),
                                        "documentKind" to
                                            str("What the document is, e.g. számla, sztornó számla, díjbekérő, nyugta."),
                                        "supplierName" to str("Seller's name."),
                                        "supplierCountry" to str("Seller's country, ISO 3166 alpha-2."),
                                        "supplierTaxNumber" to str("Seller's Hungarian tax number (adószám), e.g. 12345678-2-42."),
                                        "supplierEuVatNumber" to str("Seller's EU VAT number (közösségi adószám), e.g. IE1234567X."),
                                        "customerName" to str("Buyer's name."),
                                        "customerTaxNumbers" to
                                            mapOf(
                                                "type" to "array",
                                                "items" to mapOf("type" to "string"),
                                                "description" to "Every tax or VAT number printed for the buyer.",
                                            ),
                                        "invoiceNumber" to str("Invoice number (sorszám)."),
                                        "issueDate" to str("Issue date (kelte)."),
                                        "deliveryDate" to str("Delivery / performance date (teljesítés)."),
                                        "paymentDueDate" to str("Payment due date (fizetési határidő)."),
                                        "currency" to str("ISO 4217 currency of the amounts."),
                                        "vatLines" to
                                            vatEntries(
                                                "Every line item as printed, one entry per item, also when several items have the same " +
                                                    "VAT rate. Never merge items and never take the lines from the VAT summary.",
                                                mapOf("description" to str("The item's description as printed.")),
                                                "this item",
                                            ),
                                        "vatSummary" to
                                            vatEntries(
                                                "The VAT summary as printed: one entry per VAT rate, with its net, VAT and gross.",
                                                emptyMap(),
                                                "this rate",
                                            ),
                                        "totalNet" to str("Total net amount."),
                                        "totalVat" to str("Total VAT amount."),
                                        "totalGross" to str("Total gross amount payable."),
                                        "vatCharged" to
                                            mapOf(
                                                "type" to listOf("boolean", "null"),
                                                "description" to "Whether any VAT is charged on the invoice.",
                                            ),
                                        "goodsOrServices" to
                                            mapOf("type" to listOf("string", "null"), "enum" to listOf("GOODS", "SERVICES", "MIXED", null)),
                                        "reverseChargeText" to
                                            str(
                                                "Any reverse-charge or exemption wording printed, verbatim " +
                                                    "(e.g. 'fordított adózás', 'Reverse charge', 'Article 196').",
                                            ),
                                        "billingKind" to
                                            mapOf(
                                                "type" to listOf("string", "null"),
                                                "enum" to BillingKind.entries.map { it.name } + listOf(null),
                                                "description" to "What the invoice bills: one supply, a service period or a prepayment.",
                                            ),
                                        "billingPeriodStart" to
                                            str(
                                                "First day of the service period billed, for PERIODIC: from the header, or from the " +
                                                    "line items when every line bills the same period.",
                                            ),
                                        "billingPeriodEnd" to
                                            str(
                                                "Last day of the service period billed, for PERIODIC: from the header, or from the " +
                                                    "line items when every line bills the same period.",
                                            ),
                                        "linePeriods" to
                                            mapOf(
                                                "type" to "array",
                                                "description" to
                                                    "Every line item with the period it bills, as printed on the line; " +
                                                    "a line without a printed period has null days.",
                                                "items" to
                                                    mapOf(
                                                        "type" to "object",
                                                        "properties" to
                                                            mapOf(
                                                                "description" to str("The line's description as printed."),
                                                                "amount" to str("The line's amount as printed."),
                                                                "periodStart" to str("First day of the period this line bills."),
                                                                "periodEnd" to str("Last day of the period this line bills."),
                                                            ),
                                                    ),
                                            ),
                                        "paidDate" to str("Day the invoice was paid, when the document states it."),
                                        "notes" to str("Anything unusual that affects bookkeeping."),
                                        "fieldConfidence" to
                                            mapOf(
                                                "type" to "object",
                                                "description" to
                                                    "Confidence 0-1 per filled field, keyed by field name " +
                                                    "(e.g. totalGross, issueDate, vatLines).",
                                                "additionalProperties" to mapOf("type" to "number", "minimum" to 0, "maximum" to 1),
                                            ),
                                        "unreadableFields" to
                                            mapOf(
                                                "type" to "array",
                                                "items" to mapOf("type" to "string"),
                                                "description" to "Names of fields printed on the document but not legible.",
                                            ),
                                    ).mapValues { JsonValue.from(it.value) },
                                ).build(),
                        ).required(listOf("isInvoice"))
                        .build(),
                ).build()
    }
}
