package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.ExtractionMeta
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.GoodsOrServices
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLinePeriod
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.PrintedTaxIds
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException

/** Claude's reading of an invoice as the app's invoice data, for the first extraction and a re-extraction alike. */
@Component
class ExtractedInvoices(
    private val invoices: InvoiceService,
    private val json: Json,
) {
    fun toInvoiceData(
        documentId: DocumentId,
        source: InvoiceSourceKind,
        x: ExtractedInvoice,
    ): InvoiceData {
        val currency =
            x.currency
                ?.trim()
                ?.uppercase()
                ?.takeIf { it.matches(Regex("[A-Z]{3}")) }
        val supplier = PrintedTaxIds.route(listOf(x.supplierTaxNumber, x.supplierEuVatNumber))
        val customer = PrintedTaxIds.route(x.customerTaxNumbers)
        val read = ReadLines.of(x.vatLines, x.vatSummary, currency, ::decimal)
        return InvoiceData(
            direction = invoices.directionFor(supplier.taxNumberField, supplier.euVatNumber),
            source = source,
            documentId = documentId,
            invoiceNumber = x.invoiceNumber?.trim(),
            supplierName = x.supplierName,
            supplierTaxNumber = supplier.taxNumberField,
            supplierEuVatNumber = supplier.euVatNumber,
            supplierCountry = x.supplierCountry?.uppercase()?.take(2),
            customerName = x.customerName,
            customerTaxNumber = customer.taxNumberField,
            customerEuVatNumber = customer.euVatNumber,
            issueDate = date(x.issueDate),
            deliveryDate = date(x.deliveryDate),
            paymentDueDate = date(x.paymentDueDate),
            currency = currency,
            netAmount = decimal(x.totalNet),
            vatAmount = decimal(x.totalVat),
            grossAmount = decimal(x.totalGross),
            goodsOrServices = x.goodsOrServices?.let { runCatching { GoodsOrServices.valueOf(it) }.getOrNull() },
            reverseChargeText = x.reverseChargeText,
            billingKind = x.billingKind?.let { kind -> BillingKind.entries.firstOrNull { it.name == kind.trim() } },
            billingPeriodStart = periodDay(x.billingPeriodStart) { it.atDay(1) },
            billingPeriodEnd = periodDay(x.billingPeriodEnd) { it.atEndOfMonth() },
            linePeriods = linePeriods(x),
            paidDate = date(x.paidDate),
            extractionJson = json.write(x),
            lines = read.lines,
            sourceIssues = read.issues,
        ).let { data ->
            val values = InvoiceFields.values(data)
            data.copy(
                claudeValues = values,
                fieldSources = values.filterValues { it != null }.mapValues { FieldSource.CLAUDE },
                extractionMeta = extractionMeta(x, data),
                verification = Verification.AI_UNVERIFIED,
            )
        }
    }

    /** Each line's billed period as printed; a day that is not a clean date or month stays unknown. */
    private fun linePeriods(x: ExtractedInvoice): List<InvoiceLinePeriod> =
        x.linePeriods.map { l ->
            InvoiceLinePeriod(
                description = l.description?.trim()?.takeIf { it.isNotEmpty() },
                amount = decimal(l.amount),
                periodStart = periodDay(l.periodStart) { it.atDay(1) },
                periodEnd = periodDay(l.periodEnd) { it.atEndOfMonth() },
            )
        }

    /** Claude's own notes on the reading, limited to the invoice's fields. */
    private fun extractionMeta(
        x: ExtractedInvoice,
        data: InvoiceData,
    ): ExtractionMeta {
        val meta =
            ExtractionMeta(
                confidence = x.fieldConfidence.mapKeys { InvoiceFields.fromExtraction(it.key) },
                unreadable = x.unreadableFields.map(InvoiceFields::fromExtraction).distinct(),
            )
        // A value printed but not a clean number, date or known kind is as good as unreadable.
        val unparsed =
            listOf(
                "netAmount" to (x.totalNet to data.netAmount),
                "vatAmount" to (x.totalVat to data.vatAmount),
                "grossAmount" to (x.totalGross to data.grossAmount),
                "issueDate" to (x.issueDate to data.issueDate),
                "deliveryDate" to (x.deliveryDate to data.deliveryDate),
                "paymentDueDate" to (x.paymentDueDate to data.paymentDueDate),
                "billingKind" to (x.billingKind to data.billingKind),
                "billingPeriodStart" to (x.billingPeriodStart to data.billingPeriodStart),
                "billingPeriodEnd" to (x.billingPeriodEnd to data.billingPeriodEnd),
                "paidDate" to (x.paidDate to data.paidDate),
            ).filter { (_, v) -> !v.first.isNullOrBlank() && v.second == null }.map { it.first }
        val lineDayUnparsed =
            x.linePeriods.zip(data.linePeriods).any { (printed, read) ->
                (!printed.periodStart.isNullOrBlank() && read.periodStart == null) ||
                    (!printed.periodEnd.isNullOrBlank() && read.periodEnd == null)
            }
        val unparsedLines = if (lineDayUnparsed) listOf(InvoiceFields.LINE_PERIODS) else emptyList()
        return meta.copy(
            unreadable = (meta.unreadable.filter { it in InvoiceFields.NAMES } + unparsed + unparsedLines).distinct(),
            confidence = meta.confidence.filterKeys { it in InvoiceFields.NAMES },
        )
    }

    private companion object {
        /** A printed value that is not a clean decimal stays unknown rather than being repaired. */
        fun decimal(text: String?): BigDecimal? =
            text?.trim()?.takeIf { it.isNotEmpty() }?.let {
                try {
                    BigDecimal(it)
                } catch (_: NumberFormatException) {
                    null
                }
            }

        /**
         * A day of the billed period: a date, or a calendar month (YYYY-MM) where a month is billed,
         * whose day [ofMonth] picks (its first for the start, its last for the end).
         */
        fun periodDay(
            text: String?,
            ofMonth: (YearMonth) -> LocalDate,
        ): LocalDate? {
            val month = text?.trim()?.takeIf { MONTH.matches(it) } ?: return date(text)
            return ofMonth(YearMonth.parse(month))
        }

        private val MONTH = Regex("""\d{4}-(0[1-9]|1[0-2])""")

        fun date(text: String?): LocalDate? =
            text?.trim()?.takeIf { it.isNotEmpty() }?.let {
                try {
                    LocalDate.parse(it)
                } catch (_: DateTimeParseException) {
                    null
                }
            }
    }
}
