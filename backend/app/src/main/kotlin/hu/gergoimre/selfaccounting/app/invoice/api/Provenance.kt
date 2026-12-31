package hu.gergoimre.selfaccounting.app.invoice.api

import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal

/** Who set a field's current value; BANK: the payment day, taken from the bank row that pays the invoice. */
enum class FieldSource { CLAUDE, NAV, OWNER, BANK }

/**
 * How far an invoice's data is verified:
 * - AI_UNVERIFIED: read by Claude, not confirmed by the owner, not covered by NAV;
 * - NAV_VERIFIED: NAV Online Számla holds the invoice and its data was taken from there;
 * - OWNER_VERIFIED: the owner confirmed it (only the confirm action sets this; edits alone do not);
 * - MANUAL: typed in by the owner.
 */
enum class Verification { AI_UNVERIFIED, NAV_VERIFIED, OWNER_VERIFIED, MANUAL }

@Schema(description = "One field of an invoice: its current value, who set it, and what the sources said.")
data class FieldProvenance(
    @field:Schema(description = "Current value; dates ISO, amounts plain decimals") val value: String?,
    @field:Schema(description = "Who set the current value; null when nobody has") val source: FieldSource?,
    @field:Schema(description = "Claude's confidence (0–1) in its reading of the field, while Claude's value stands") val confidence:
        BigDecimal?,
    @field:Schema(description = "The value the source gave (NAV's, else Claude's), when the current one differs from it") val originalValue:
        String?,
    @field:Schema(description = "NAV's value, when NAV reported the field") val navValue: String?,
)

/** What Claude said about its own reading, by invoice field name. */
data class ExtractionMeta(
    val confidence: Map<String, BigDecimal> = emptyMap(),
    val unreadable: List<String> = emptyList(),
)

/**
 * The invoice fields provenance is tracked for, with a language-neutral string value each, so
 * a source's values, the current ones and a patch's before/after compare the same way.
 */
object InvoiceFields {
    const val LINES = "lines"
    const val LINE_PERIODS = "linePeriods"

    /** One tracked field: its value on an invoice and on a source's reading, and how an invoice takes it from a reading. */
    private class Field(
        val name: String,
        val ofInvoice: (Invoice) -> Any?,
        val ofData: (InvoiceData) -> Any?,
        val take: (Invoice, InvoiceData) -> Invoice,
    )

    private val FIELDS =
        listOf(
            Field("direction", Invoice::direction, InvoiceData::direction) { i, d -> i.copy(direction = d.direction) },
            Field("invoiceNumber", Invoice::invoiceNumber, InvoiceData::invoiceNumber) { i, d -> i.copy(invoiceNumber = d.invoiceNumber) },
            Field("supplierName", Invoice::supplierName, InvoiceData::supplierName) { i, d -> i.copy(supplierName = d.supplierName) },
            Field(
                "supplierTaxNumber",
                Invoice::supplierTaxNumber,
                InvoiceData::supplierTaxNumber,
            ) { i, d -> i.copy(supplierTaxNumber = d.supplierTaxNumber) },
            Field(
                "supplierEuVatNumber",
                Invoice::supplierEuVatNumber,
                InvoiceData::supplierEuVatNumber,
            ) { i, d -> i.copy(supplierEuVatNumber = d.supplierEuVatNumber) },
            Field(
                "supplierCountry",
                Invoice::supplierCountry,
                InvoiceData::supplierCountry,
            ) { i, d -> i.copy(supplierCountry = d.supplierCountry) },
            Field("customerName", Invoice::customerName, InvoiceData::customerName) { i, d -> i.copy(customerName = d.customerName) },
            Field(
                "customerTaxNumber",
                Invoice::customerTaxNumber,
                InvoiceData::customerTaxNumber,
            ) { i, d -> i.copy(customerTaxNumber = d.customerTaxNumber) },
            Field(
                "customerEuVatNumber",
                Invoice::customerEuVatNumber,
                InvoiceData::customerEuVatNumber,
            ) { i, d -> i.copy(customerEuVatNumber = d.customerEuVatNumber) },
            Field(
                "customerCountry",
                Invoice::customerCountry,
                InvoiceData::customerCountry,
            ) { i, d -> i.copy(customerCountry = d.customerCountry) },
            Field("issueDate", Invoice::issueDate, InvoiceData::issueDate) { i, d -> i.copy(issueDate = d.issueDate) },
            Field("deliveryDate", Invoice::deliveryDate, InvoiceData::deliveryDate) { i, d -> i.copy(deliveryDate = d.deliveryDate) },
            Field(
                "paymentDueDate",
                Invoice::paymentDueDate,
                InvoiceData::paymentDueDate,
            ) { i, d -> i.copy(paymentDueDate = d.paymentDueDate) },
            Field("currency", Invoice::currency, InvoiceData::currency) { i, d -> i.copy(currency = d.currency) },
            Field("netAmount", Invoice::netAmount, InvoiceData::netAmount) { i, d -> i.copy(netAmount = d.netAmount) },
            Field("vatAmount", Invoice::vatAmount, InvoiceData::vatAmount) { i, d -> i.copy(vatAmount = d.vatAmount) },
            Field("grossAmount", Invoice::grossAmount, InvoiceData::grossAmount) { i, d -> i.copy(grossAmount = d.grossAmount) },
            Field("fxRate", Invoice::fxRate, InvoiceData::fxRate) { i, d -> i.copy(fxRate = d.fxRate) },
            Field(
                "goodsOrServices",
                Invoice::goodsOrServices,
                InvoiceData::goodsOrServices,
            ) { i, d -> i.copy(goodsOrServices = d.goodsOrServices) },
            Field(
                "reverseChargeText",
                Invoice::reverseChargeText,
                InvoiceData::reverseChargeText,
            ) { i, d -> i.copy(reverseChargeText = d.reverseChargeText) },
            Field("billingKind", Invoice::billingKind, InvoiceData::billingKind) { i, d -> i.copy(billingKind = d.billingKind) },
            Field(
                "billingPeriodStart",
                Invoice::billingPeriodStart,
                InvoiceData::billingPeriodStart,
            ) { i, d -> i.copy(billingPeriodStart = d.billingPeriodStart) },
            Field(
                "billingPeriodEnd",
                Invoice::billingPeriodEnd,
                InvoiceData::billingPeriodEnd,
            ) { i, d -> i.copy(billingPeriodEnd = d.billingPeriodEnd) },
            Field(LINE_PERIODS, Invoice::linePeriods, InvoiceData::linePeriods) { i, d -> i.copy(linePeriods = d.linePeriods) },
            Field("paidDate", Invoice::paidDate, InvoiceData::paidDate) { i, d -> i.copy(paidDate = d.paidDate) },
            Field(LINES, Invoice::lines, InvoiceData::lines) { i, d -> i.copy(lines = d.lines) },
        )

    private val FIELDS_BY_NAME = FIELDS.associateBy { it.name }

    val NAMES = FIELDS.map { it.name }

    /**
     * NAV's values win over a document's for these: the header amounts, the dates, the tax numbers (and the lines carrying the
     * amounts).
     */
    val NAV_AUTHORITATIVE =
        setOf(
            "issueDate",
            "deliveryDate",
            "paymentDueDate",
            "currency",
            "netAmount",
            "vatAmount",
            "grossAmount",
            "fxRate",
            "supplierTaxNumber",
            "supplierEuVatNumber",
            "customerTaxNumber",
            "customerEuVatNumber",
            LINES,
        )

    /** Claude's field names (ExtractedInvoice) that differ from the invoice's. */
    private val FROM_EXTRACTION =
        mapOf(
            "totalNet" to "netAmount",
            "totalVat" to "vatAmount",
            "totalGross" to "grossAmount",
            "customerTaxNumbers" to "customerTaxNumber",
            "vatLines" to LINES,
        )

    fun fromExtraction(name: String): String = FROM_EXTRACTION[name] ?: name

    fun values(i: Invoice): Map<String, String?> = FIELDS.associate { it.name to string(it.ofInvoice(i)) }

    fun values(d: InvoiceData): Map<String, String?> = FIELDS.associate { it.name to string(it.ofData(d)) }

    fun string(value: Any?): String? =
        when (value) {
            null -> {
                null
            }

            is BigDecimal -> {
                value.stripTrailingZeros().toPlainString()
            }

            is Enum<*> -> {
                value.name
            }

            is List<*> -> {
                value
                    .mapNotNull { item ->
                        when (item) {
                            is InvoiceLine -> listOf(item.vatRate, item.netAmount, item.vatAmount, item.grossAmount)
                            is InvoiceLinePeriod -> listOf(item.description, item.amount, item.periodStart, item.periodEnd)
                            else -> null
                        }
                    }.takeIf { it.isNotEmpty() }
                    ?.joinToString("; ") { parts -> parts.joinToString("|") { string(it).orEmpty() } }
            }

            is String -> {
                value.takeIf { it.isNotBlank() }
            }

            else -> {
                value.toString()
            }
        }

    /** [a] and [b] carry the same figures: rate, net, VAT and gross, as [string] writes a line. */
    fun sameFigures(
        a: InvoiceLine,
        b: InvoiceLine,
    ): Boolean = string(listOf(a)) == string(listOf(b))

    /** [invoice] with the named fields taken from [from]; the HUF amounts follow in the caller. */
    fun take(
        invoice: Invoice,
        from: InvoiceData,
        names: Collection<String>,
    ): Invoice =
        names.fold(invoice) { i, name ->
            requireNotNull(FIELDS_BY_NAME[name]) { "Unknown invoice field $name" }.take(i, from)
        }

    /** Fields whose value differs between [before] and [after], with both values. */
    fun diff(
        before: Map<String, String?>,
        after: Map<String, String?>,
    ): Map<String, Map<String, String?>> =
        NAMES.filter { before[it] != after[it] }.associateWith { mapOf("before" to before[it], "after" to after[it]) }

    /** The parts of a line, as keyed in [provenance]: `lines[<0-based index>].<part>`. */
    val LINE_PARTS = listOf("vatRate", "netAmount", "vatAmount", "grossAmount")

    fun lineField(
        index: Int,
        part: String,
    ) = "$LINES[$index].$part"

    /**
     * Each field's current value, source, Claude's confidence (while Claude's value stands), the
     * source's original when the current value differs (NAV's when NAV has the field, else
     * Claude's), and NAV's value. Lines are listed part by part (`lines[0].netAmount`); they share the
     * source of the lines as a whole.
     */
    fun provenance(i: Invoice): Map<String, FieldProvenance> {
        val current = values(i)
        val header =
            NAMES.filter { it != LINES }.associateWith { name ->
                entry(
                    current[name],
                    i.fieldSources[name],
                    i.extractionMeta?.confidence?.get(name),
                    i.navValues?.get(name),
                    i.claudeValues?.get(name),
                )
            }
        val now = i.lines.map { l -> listOf(l.vatRate, l.netAmount, l.vatAmount, l.grossAmount).map(::string) }
        val nav = splitLines(i.navValues?.get(LINES))
        val claude = splitLines(i.claudeValues?.get(LINES))
        val source = i.fieldSources[LINES]
        val confidence = i.extractionMeta?.confidence?.get(LINES)
        val lines =
            (0 until maxOf(now.size, nav.size, claude.size)).flatMap { index ->
                LINE_PARTS.mapIndexed { p, part ->
                    lineField(index, part) to
                        entry(
                            now.getOrNull(index)?.get(p),
                            source,
                            confidence,
                            nav.getOrNull(index)?.get(p),
                            claude.getOrNull(index)?.get(p),
                        )
                }
            }
        return header + lines
    }

    /**
     * An owner's edit covers the lines as a whole and stays on a field set back: a value equal to what
     * NAV (else Claude) gave is still theirs, so only what the owner really changed reads as the owner's.
     */
    private fun entry(
        value: String?,
        source: FieldSource?,
        confidence: BigDecimal?,
        nav: String?,
        claude: String?,
    ): FieldProvenance {
        val original = nav ?: claude
        val shown =
            when {
                source != FieldSource.OWNER || value == null -> source
                value == nav -> FieldSource.NAV
                nav == null && value == claude -> FieldSource.CLAUDE
                else -> source
            }
        return FieldProvenance(value, shown, confidence.takeIf { source == FieldSource.CLAUDE }, original.takeIf { it != value }, nav)
    }

    /** The stored `rate|net|vat|gross; ...` form of the lines, back to one list of parts per line. */
    internal fun splitLines(stored: String?): List<List<String?>> =
        stored?.split("; ")?.map { line -> line.split("|").map { it.ifEmpty { null } } } ?: emptyList()
}
