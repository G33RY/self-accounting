package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.app.partner.api.PostalAddress
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import java.math.BigDecimal
import java.time.LocalDate

enum class InvoiceDirection { OUTBOUND, INBOUND }

/**
 * One VAT line of an invoice as the source reports it, in the invoice currency. The VAT markers are
 * the source's own (NAV `vatRate`): exactly one of [vatRate], [vatExemptionCase],
 * [vatOutOfScopeCase] or [domesticReverseCharge] is normally set.
 */
data class SourceVatLine(
    val lineNumber: Int,
    val description: String?,
    /** VAT rate as a fraction (0.27); null when the line has no rate (exempt, reverse charge, out of scope). */
    val vatRate: BigDecimal?,
    val netAmount: BigDecimal,
    val vatAmount: BigDecimal,
    /** HUF amounts as reported (NAV lineNetAmountHUF / lineVatAmountHUF). */
    val netHuf: BigDecimal?,
    val vatHuf: BigDecimal?,
    val vatExemptionCase: String? = null,
    val vatOutOfScopeCase: String? = null,
    val domesticReverseCharge: Boolean = false,
    val supplyKind: SupplyKind = SupplyKind.UNKNOWN,
    val advance: Boolean = false,
)

/** What the register says about the report itself: kept for audit, never edited. */
data class SourceReport(
    val transactionId: String?,
    val operation: NavOperation,
    val originalInvoiceNumber: String?,
    val modificationIndex: Int?,
    /** The raw InvoiceData XML as NAV returned it. */
    val rawXml: ByteArray,
)

/** An invoice fetched from an external register. The app stores it; it never edits the source. */
data class SourceInvoice(
    val direction: InvoiceDirection,
    val invoiceNumber: String,
    val supplierName: String?,
    val supplierTaxNumber: String?,
    val supplierEuVatNumber: String?,
    val supplierCountry: String?,
    val customerName: String?,
    val customerTaxNumber: String?,
    val customerEuVatNumber: String?,
    val customerCountry: String?,
    val customerVatStatus: CustomerVatStatus?,
    val issueDate: LocalDate,
    val deliveryDate: LocalDate?,
    val paymentDueDate: LocalDate?,
    val currency: String,
    val exchangeRate: BigDecimal?,
    val netAmount: BigDecimal,
    val vatAmount: BigDecimal,
    val grossAmount: BigDecimal,
    val periodicSettlement: Boolean,
    val lines: List<SourceVatLine>,
    val report: SourceReport,
    /** Blocking problems found while mapping (e.g. a VAT marker the classifier does not take). */
    val issues: List<Issue>,
    val supplierAddress: PostalAddress? = null,
    val customerAddress: PostalAddress? = null,
    val supplierBankAccount: String? = null,
    val supplierGroupMemberTaxNumber: String? = null,
    val customerGroupMemberTaxNumber: String? = null,
) {
    /** True for a modifying or storno invoice (módosító/érvénytelenítő); stored, then reviewed. */
    val isModification: Boolean get() = report.operation != NavOperation.CREATE
}

/**
 * Port to the NAV Online Számla register, implemented with the `nav` module's client and faked in
 * tests. The app calls it with windows of at most 35 days, as the queryInvoiceDigest API allows.
 */
interface InvoiceSource {
    /** False when credentials are missing; the sync job then records a skipped run. */
    val enabled: Boolean

    /**
     * Every invoice of [direction] issued in [from]..[to] (inclusive), plus the other members of the
     * modification chain of any modifying or storno invoice among them. Throws on any failure: a
     * partial result must not be taken for a complete one.
     */
    fun fetch(
        direction: InvoiceDirection,
        from: LocalDate,
        to: LocalDate,
    ): List<SourceInvoice>
}
