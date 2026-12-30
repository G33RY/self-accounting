package hu.gergoimre.selfaccounting.nav.onlineszamla

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/**
 * One invoice as NAV Online Számla holds it: a faithful, NAV-independent projection of `InvoiceData`
 * (invoiceData.xsd v3.0). It carries NAV's own VAT markers unchanged; deciding the VAT treatment is
 * core's job, not this module's.
 *
 * Amounts are in the invoice currency unless the name ends in `Huf`. Optional XSD elements stay
 * nullable: a missing value is never replaced by a default.
 */
data class NavInvoice(
    /** Seen from the technical user's taxpayer: OUTBOUND when they issued it, INBOUND when they received it. */
    val direction: InvoiceDirection,
    val invoiceNumber: String,
    val issueDate: LocalDate,
    val category: InvoiceCategory,
    /** True when the data report is the invoice itself (completenessIndicator). */
    val completeInvoice: Boolean,
    /** Index within a batch modification (batchInvoice); null for an ordinary invoice. */
    val batchIndex: Int?,
    /** The operation that created this data report; known from digests and transaction status, not from InvoiceData itself. */
    val operation: InvoiceOperation?,
    val modification: ModificationReference?,
    val supplier: Supplier,
    val customer: Customer?,
    /** Teljesítés dátuma. */
    val deliveryDate: LocalDate,
    val deliveryPeriod: DatePeriod?,
    val accountingDeliveryDate: LocalDate?,
    val periodicalSettlement: Boolean?,
    val smallBusinessIndicator: Boolean?,
    val currency: String,
    /** HUF per one unit of [currency]. */
    val exchangeRate: BigDecimal,
    val utilitySettlement: Boolean?,
    val selfBilling: Boolean?,
    val paymentMethod: PaymentMethod?,
    /** Fizetési határidő. */
    val paymentDate: LocalDate?,
    /** Pénzforgalmi elszámolás (Áfa tv. 196/B. §). */
    val cashAccounting: Boolean?,
    val appearance: InvoiceAppearance?,
    val lines: List<InvoiceLine>,
    val summary: InvoiceSummary,
    /** When NAV stored the data report and in which transaction; null when not queried from NAV. */
    val audit: AuditData?,
)

enum class InvoiceDirection { OUTBOUND, INBOUND }

enum class InvoiceCategory { NORMAL, SIMPLIFIED, AGGREGATE }

enum class InvoiceOperation { CREATE, MODIFY, STORNO }

enum class PaymentMethod { TRANSFER, CASH, CARD, VOUCHER, OTHER }

enum class InvoiceAppearance { PAPER, ELECTRONIC, EDI, UNKNOWN }

enum class CustomerVatStatus {
    /** Domestic VAT subject (has a Hungarian tax number). */
    DOMESTIC,

    /** Any other non-private customer: foreign businesses, or domestic non-VAT subjects. */
    OTHER,

    /** A private person (natural person, not a VAT subject). */
    PRIVATE_PERSON,
}

enum class LineNature { PRODUCT, SERVICE, OTHER }

data class DatePeriod(
    val start: LocalDate,
    val end: LocalDate,
)

/** A modification or storno document's link to the invoice it modifies (invoiceReference). */
data class ModificationReference(
    val originalInvoiceNumber: String,
    /** True when the original was never reported to NAV. */
    val modifyWithoutMaster: Boolean,
    val modificationIndex: Int,
)

/** Hungarian tax number in parts: törzsszám (8 digits), ÁFA-kód (1 digit), megyekód (2 digits). */
data class HuTaxNumber(
    val taxpayerId: String,
    val vatCode: String?,
    val countyCode: String?,
)

data class Address(
    val countryCode: String,
    val postalCode: String,
    val city: String,
    val region: String?,
    /** Simple address: the free-text detail; detailed address: street, category and number joined. */
    val street: String?,
)

data class Supplier(
    val name: String,
    val taxNumber: HuTaxNumber,
    val groupMemberTaxNumber: HuTaxNumber?,
    val communityVatNumber: String?,
    val address: Address,
    val bankAccountNumber: String?,
    /** Alanyi adómentesség (AAM, Áfa tv. XIII. fejezet) according to the supplier. */
    val individualExemption: Boolean?,
)

data class Customer(
    val vatStatus: CustomerVatStatus,
    val name: String?,
    val taxNumber: HuTaxNumber?,
    val groupMemberTaxNumber: HuTaxNumber?,
    val communityVatNumber: String?,
    val thirdStateTaxId: String?,
    val address: Address?,
    val bankAccountNumber: String?,
)

/**
 * NAV's VAT marker for a line or a summary row (VatRateType): exactly one of these per row. The case
 * codes are NAV's own (spec v3.0 "ÁFA tartalmú mezők"), kept as text so an unknown future code still
 * arrives and can block classification.
 */
sealed interface VatRate {
    /** Applied VAT rate as a fraction, e.g. 0.27. */
    data class Percentage(
        val rate: BigDecimal,
    ) : VatRate

    /** Simplified invoice: VAT content (áfatartalom) as a fraction, e.g. 0.2126. */
    data class Content(
        val rate: BigDecimal,
    ) : VatRate

    /** Tax exempt (Áfa tv. 169. § m)): case AAM, TAM, KBAET, KBAUK, EAM, NAM, UNKNOWN. */
    data class Exemption(
        val case: String,
        val reason: String,
    ) : VatRate

    /** Outside the scope of Hungarian VAT: case ATK, EUFAD37, EUFADE, EUE, HO, UNKNOWN. */
    data class OutOfScope(
        val case: String,
        val reason: String,
    ) : VatRate

    /** Domestic reverse charge (Áfa tv. 142. §). */
    data object DomesticReverseCharge : VatRate

    /** Margin scheme (Áfa tv. 169. § p), q)): TRAVEL_AGENCY, SECOND_HAND, ARTWORK, ANTIQUES. */
    data class MarginScheme(
        val indicator: String,
    ) : VatRate

    /** Tax base and charged VAT do not match (e.g. advance invoices): the rate and NAV's case code. */
    data class AmountMismatch(
        val rate: BigDecimal,
        val case: String,
    ) : VatRate

    /** No VAT charged under Áfa tv. 17. §. */
    data object NoVatCharge : VatRate
}

data class LineModificationReference(
    val lineNumberReference: Int,
    val lineOperation: LineOperation,
)

enum class LineOperation { CREATE, MODIFY }

/** The amounts of one line: normal invoices carry net/VAT/gross, simplified ones only gross. */
sealed interface LineAmounts {
    data class Normal(
        val vatRate: VatRate,
        val netAmount: BigDecimal,
        val netAmountHuf: BigDecimal,
        val vatAmount: BigDecimal?,
        val vatAmountHuf: BigDecimal?,
        val grossAmount: BigDecimal?,
        val grossAmountHuf: BigDecimal?,
    ) : LineAmounts

    data class Simplified(
        val vatRate: VatRate,
        val grossAmount: BigDecimal,
        val grossAmountHuf: BigDecimal,
    ) : LineAmounts
}

data class InvoiceLine(
    val lineNumber: Int,
    val modificationReference: LineModificationReference?,
    val nature: LineNature?,
    val description: String?,
    val quantity: BigDecimal?,
    /** NAV unit code (PIECE, HOUR, ... or OWN). */
    val unitOfMeasure: String?,
    val unitOfMeasureOwn: String?,
    val unitPrice: BigDecimal?,
    val unitPriceHuf: BigDecimal?,
    /** Előleg line (advanceIndicator). */
    val advance: Boolean,
    /** Közvetített szolgáltatás. */
    val intermediatedService: Boolean?,
    /** Null for a line that has no amounts (e.g. a text-only line). */
    val amounts: LineAmounts?,
    /** Gyűjtőszámla: the line's own exchange rate and delivery date. */
    val aggregateExchangeRate: BigDecimal?,
    val aggregateDeliveryDate: LocalDate?,
)

/** One row of `summaryByVatRate`. */
data class VatRateSummary(
    val vatRate: VatRate,
    val netAmount: BigDecimal,
    val netAmountHuf: BigDecimal,
    val vatAmount: BigDecimal,
    val vatAmountHuf: BigDecimal,
    val grossAmount: BigDecimal?,
    val grossAmountHuf: BigDecimal?,
)

/** One row of `summarySimplified`. */
data class SimplifiedSummary(
    val vatRate: VatRate,
    val vatContentGrossAmount: BigDecimal,
    val vatContentGrossAmountHuf: BigDecimal,
)

/**
 * Invoice totals. A NORMAL or AGGREGATE invoice has [byVatRate] and the net/VAT totals; a SIMPLIFIED
 * one has [simplified] instead. Gross totals are optional in the schema.
 */
data class InvoiceSummary(
    val byVatRate: List<VatRateSummary>,
    val simplified: List<SimplifiedSummary>,
    val netAmount: BigDecimal?,
    val netAmountHuf: BigDecimal?,
    val vatAmount: BigDecimal?,
    val vatAmountHuf: BigDecimal?,
    val grossAmount: BigDecimal?,
    val grossAmountHuf: BigDecimal?,
)

/** `auditData` of queryInvoiceData: when and how NAV received the data report. */
data class AuditData(
    val insertedAt: Instant,
    val transactionId: String,
    val index: Int?,
    val batchIndex: Int?,
    /** MGM (machine), OSZ (web form), XML (upload), ... */
    val source: String?,
    val originalRequestVersion: String?,
)
