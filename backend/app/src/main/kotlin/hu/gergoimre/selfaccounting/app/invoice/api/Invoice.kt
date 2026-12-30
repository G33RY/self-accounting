package hu.gergoimre.selfaccounting.app.invoice.api

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonIgnore
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.app.platform.common.HuTaxNumberFormat
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth

enum class InvoiceSourceKind { NAV, EMAIL, UPLOAD, MANUAL }

enum class InvoiceStatus { NEEDS_REVIEW, CONFIRMED, CANCELLED }

enum class ClassificationStatus { UNCLASSIFIED, NEEDS_REVIEW, CLASSIFIED, CONFIRMED }

enum class GoodsOrServices { GOODS, SERVICES, MIXED }

data class InvoiceLine(
    val lineNo: Int,
    val description: String?,
    val vatRate: BigDecimal?,
    /** In the invoice's currency; written as exact decimal text (D11). */
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val netAmount: BigDecimal?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val vatAmount: BigDecimal?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val grossAmount: BigDecimal?,
    val netHuf: Money?,
    val vatHuf: Money?,
    val vatTreatment: VatTreatment?,
    val deductibleShare: BigDecimal,
    /** Tax point when it differs from the invoice's delivery date (Áfa tv. 58.–59. §). */
    val taxPoint: LocalDate?,
    /** NAV vatExemption case (AAM, TAM, ...), as reported. */
    val vatExemptionCase: String? = null,
    /** NAV vatOutOfScope case (ATK, EUFAD37, ...), as reported. */
    val vatOutOfScopeCase: String? = null,
    /** NAV vatDomesticReverseCharge (Áfa tv. 142. §). */
    val domesticReverseCharge: Boolean = false,
    /** From NAV lineNatureIndicator; null when the source does not say. */
    val supplyKind: SupplyKind? = null,
    /** NAV advanceIndicator (előleg). */
    val advance: Boolean = false,
    /** [netHuf]/[vatHuf] are printed on the invoice (NAV HUF amounts), not converted by the app. */
    val hufPrinted: Boolean = false,
    /** Why [vatTreatment] is what it is: the classifier's rule or the owner's decision. */
    val treatmentBasis: Text? = null,
    /** The owner marked this purchase line as a capital asset (Áfa tv. 135–136. §); null otherwise. */
    val capitalAsset: CapitalAssetKind? = null,
    /** The month the marked asset was first put to its intended use: set exactly when [capitalAsset] is. */
    val capitalAssetInUseFrom: YearMonth? = null,
    /** On a sale line: the purchase invoice of the asset this line sells. */
    val soldAssetInvoiceId: InvoiceId? = null,
)

/** A sale line the owner linked to the purchase invoice of the asset it sells. */
data class AssetSale(
    val saleInvoiceId: InvoiceId,
    val lineNo: Int,
    val purchaseInvoiceId: InvoiceId,
)

/** One line item of a document and the period it bills, as printed on the line; null days when it prints none (Áfa tv. 58. §). */
@Schema(name = "InvoiceLinePeriod")
data class InvoiceLinePeriod(
    val description: String?,
    @field:Schema(description = "The line's amount as printed, in the invoice's currency")
    @field:JsonFormat(shape = JsonFormat.Shape.STRING)
    val amount: BigDecimal?,
    val periodStart: LocalDate?,
    val periodEnd: LocalDate?,
)

/** What NAV Online Számla reported about an invoice, kept for audit. */
data class NavReport(
    val transactionId: String?,
    val operation: NavOperation?,
    val originalInvoiceNumber: String?,
    val modificationIndex: Int?,
    /** Storage key of the raw InvoiceData XML. */
    val xmlKey: String?,
)

enum class NavOperation { CREATE, MODIFY, STORNO }

data class Invoice(
    val id: InvoiceId,
    val direction: InvoiceDirection,
    val source: InvoiceSourceKind,
    val documentId: DocumentId?,
    val invoiceNumber: String?,
    val navInvoiceNumber: String?,
    val supplierName: String?,
    val supplierTaxNumber: String?,
    val supplierEuVatNumber: String?,
    val supplierCountry: String?,
    val customerName: String?,
    val customerTaxNumber: String?,
    val customerEuVatNumber: String?,
    val customerCountry: String?,
    val issueDate: LocalDate?,
    val deliveryDate: LocalDate?,
    val paymentDueDate: LocalDate?,
    /**
     * ISO 4217 code of the amounts below; null while unknown. The one currency of the draft, so the
     * amounts are exact decimal text beside it rather than Money (D11, Drafts).
     */
    val currency: String?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val netAmount: BigDecimal?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val vatAmount: BigDecimal?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val grossAmount: BigDecimal?,
    val netHuf: Money?,
    val vatHuf: Money?,
    val grossHuf: Money?,
    val fxRate: BigDecimal?,
    val fxRateDate: LocalDate?,
    val fxRateSource: String?,
    val goodsOrServices: GoodsOrServices?,
    val reverseChargeText: String?,
    val status: InvoiceStatus,
    val classificationStatus: ClassificationStatus,
    /** Why the invoice is classified as it is: the classifier's issues, or the owner's decision. */
    val classificationReasons: List<Text>,
    val dedupeKey: String?,
    val lines: List<InvoiceLine>,
    val nav: NavReport,
    /** NAV customerVatStatus of the customer; null when the source does not say (a PDF). */
    val customerVatStatus: CustomerVatStatus?,
    /** NAV periodicalSettlement (Áfa tv. 58. §). */
    val periodicSettlement: Boolean,
    /** What the invoice bills, which decides a foreign supplier's supply date (Áfa tv. 55–59. §); null while unknown. */
    val billingKind: BillingKind? = null,
    /** The first and last day of the period a periodic invoice bills (Áfa tv. 58. §). */
    val billingPeriodStart: LocalDate? = null,
    val billingPeriodEnd: LocalDate? = null,
    @field:Schema(
        description =
            "Each line item's billed period as the document prints it; read when the lines bill different periods, " +
                "each of which then decides the supply date (Áfa tv. 58. §)",
    )
    val linePeriods: List<InvoiceLinePeriod> = emptyList(),
    /** The day the invoice was paid, as printed on it or set by the owner (Áfa tv. 59. §). */
    val paidDate: LocalDate? = null,
    /** Blocking problems found while reading the source, e.g. a NAV VAT marker the classifier cannot take. */
    val sourceIssues: List<Issue>,
    val verification: Verification,
    val verifiedAt: OffsetDateTime?,
    val verifiedBy: String?,
    /** Who set each field's current value; a field without an entry has never been set. */
    val fieldSources: Map<String, FieldSource>,
    /** Claude's reading, by field, as received; never changed. */
    @get:JsonIgnore val claudeValues: Map<String, String?>?,
    /**
     * NAV's data, by field, as reported; never changed, except its `lines` once by the NAV remap, when
     * line VAT stored as 0 was read again from the stored XML (NavInvoiceRemaps).
     */
    @get:JsonIgnore val navValues: Map<String, String?>?,
    @get:JsonIgnore val extractionMeta: ExtractionMeta?,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    @field:Schema(description = "Grows with every change; send it back as If-Match (the ETag) when writing the invoice")
    val version: Int,
    @field:Schema(description = "The partner the invoice is with and how the link was made; null while nobody is linked")
    val partnerLink: InvoicePartnerLink? = null,
    @field:Schema(description = "The supplier's address as printed (NAV reports it)") val supplierAddress: PostalAddress? = null,
    @field:Schema(description = "The customer's address as printed (NAV reports it)") val customerAddress: PostalAddress? = null,
    @field:Schema(description = "The supplier's bank account as printed (NAV reports it)") val supplierBankAccount: String? = null,
    @field:Schema(description = "NAV groupMemberTaxNumber: the supplier's own tax number when it invoices as a VAT group member")
    val supplierGroupMemberTaxNumber: String? = null,
    @field:Schema(description = "NAV groupMemberTaxNumber of the customer")
    val customerGroupMemberTaxNumber: String? = null,
    @field:Schema(description = "In the invoice list only: the storno that cancels this original, the latest when several; else null")
    val cancelledBy: ChainInvoiceRef? = null,
    @field:Schema(description = "What the bank rows and cash paying it cover (InvoicePayment.of); null for a draft without amounts")
    val payment: InvoicePayment? = null,
) {
    /** True for a purchase: the partner is the supplier; for a sale, the customer. */
    @get:JsonIgnore val partnerIsSupplier: Boolean get() = direction == InvoiceDirection.INBOUND
}

/** How an invoice's partner link was made: by a printed identifier, by the printed name alone, or by the owner. */
enum class InvoicePartnerBasis { IDENTIFIER, NAME, OWNER }

data class InvoicePartnerLink(
    val partnerId: PartnerId,
    val basis: InvoicePartnerBasis,
    @field:Schema(description = "Who chose the partner, for an OWNER link") val linkedBy: String?,
    val linkedAt: OffsetDateTime?,
)

/** Fields to write when creating an invoice; everything optional except where it comes from. */
data class InvoiceData(
    val direction: InvoiceDirection,
    val source: InvoiceSourceKind,
    val documentId: DocumentId? = null,
    val invoiceNumber: String? = null,
    val navInvoiceNumber: String? = null,
    val supplierName: String? = null,
    val supplierTaxNumber: String? = null,
    val supplierEuVatNumber: String? = null,
    val supplierCountry: String? = null,
    val customerName: String? = null,
    val customerTaxNumber: String? = null,
    val customerEuVatNumber: String? = null,
    val customerCountry: String? = null,
    val issueDate: LocalDate? = null,
    val deliveryDate: LocalDate? = null,
    val paymentDueDate: LocalDate? = null,
    val currency: String? = null,
    val netAmount: BigDecimal? = null,
    val vatAmount: BigDecimal? = null,
    val grossAmount: BigDecimal? = null,
    val netHuf: Money? = null,
    val vatHuf: Money? = null,
    val grossHuf: Money? = null,
    val fxRate: BigDecimal? = null,
    val fxRateDate: LocalDate? = null,
    val fxRateSource: String? = null,
    val goodsOrServices: GoodsOrServices? = null,
    val reverseChargeText: String? = null,
    val extractionJson: String? = null,
    val lines: List<InvoiceLine> = emptyList(),
    val nav: NavReport = NavReport(null, null, null, null, null),
    val customerVatStatus: CustomerVatStatus? = null,
    val periodicSettlement: Boolean = false,
    val billingKind: BillingKind? = null,
    val billingPeriodStart: LocalDate? = null,
    val billingPeriodEnd: LocalDate? = null,
    val linePeriods: List<InvoiceLinePeriod> = emptyList(),
    val paidDate: LocalDate? = null,
    val sourceIssues: List<Issue> = emptyList(),
    val verification: Verification = Verification.AI_UNVERIFIED,
    val fieldSources: Map<String, FieldSource> = emptyMap(),
    val claudeValues: Map<String, String?>? = null,
    val navValues: Map<String, String?>? = null,
    val extractionMeta: ExtractionMeta? = null,
    val supplierAddress: PostalAddress? = null,
    val customerAddress: PostalAddress? = null,
    val supplierBankAccount: String? = null,
    val supplierGroupMemberTaxNumber: String? = null,
    val customerGroupMemberTaxNumber: String? = null,
)

/**
 * The key that makes the same invoice from NAV, e-mail and upload one row: direction, issuer and
 * invoice number. The issuer is the Hungarian törzsszám when there is one (NAV and printed tax
 * numbers differ only in the suffix), else the EU VAT number, else the name.
 */
object InvoiceKeys {
    /** An EU VAT number this short is a bare prefix and names no issuer. */
    private const val PREFIX_ONLY_EU_VAT_LENGTH = 4

    fun dedupeKey(
        direction: InvoiceDirection,
        invoiceNumber: String?,
        supplierTaxNumber: String?,
        supplierEuVatNumber: String?,
        supplierName: String?,
    ): String? {
        val number = normalisedNumber(invoiceNumber) ?: return null
        // A Hungarian supplier's HU közösségi adószám names the same törzsszám NAV reports.
        val euVat = supplierEuVatNumber?.uppercase()?.filter(Char::isLetterOrDigit)
        val issuer =
            taxNumberBase(supplierTaxNumber)
                ?: euVat?.takeIf { it.startsWith("HU") }?.drop(2)?.takeIf {
                    it.length == HuTaxNumberFormat.TORZSSZAM_DIGITS &&
                        it.all(Char::isDigit)
                }
                ?: euVat?.takeIf { it.length > PREFIX_ONLY_EU_VAT_LENGTH }
                ?: supplierName?.lowercase()?.filter(Char::isLetterOrDigit)?.takeIf { it.isNotEmpty() }
                ?: return null
        return "${direction.name}|$issuer|$number"
    }

    /** An invoice number as the keys compare it: upper case, without whitespace; null when nothing is left. */
    fun normalisedNumber(invoiceNumber: String?): String? =
        invoiceNumber?.uppercase()?.filterNot(Char::isWhitespace)?.takeIf { it.isNotEmpty() }

    /** Hungarian adószám 12345678-1-42 → 12345678. */
    fun taxNumberBase(taxNumber: String?): String? =
        taxNumber
            ?.filter(Char::isDigit)
            ?.takeIf { it.length == HuTaxNumberFormat.TORZSSZAM_DIGITS || it.length == HuTaxNumberFormat.DIGITS }
            ?.take(HuTaxNumberFormat.TORZSSZAM_DIGITS)
}
