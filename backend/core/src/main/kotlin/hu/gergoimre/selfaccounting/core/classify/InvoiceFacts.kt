package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import java.math.BigDecimal
import java.time.LocalDate

enum class InvoiceDirection {
    /** Issued by the taxpayer (NAV OUTBOUND). */
    OUTBOUND,

    /** Received by the taxpayer (NAV INBOUND, or a foreign supplier's PDF). */
    INBOUND,
}

/** NAV Online Számla customerVatStatus of the customer on an invoice. */
enum class CustomerVatStatus {
    /** Hungarian taxable person (has a Hungarian tax number). */
    DOMESTIC,

    /** Other: a foreign taxable person, or a domestic one without a tax number. */
    OTHER,

    /** Private person (non-taxable). */
    PRIVATE_PERSON,
}

enum class SupplyKind { SERVICE, GOODS, UNKNOWN }

/**
 * One VAT-relevant line or rate summary of an invoice, in the invoice currency. The VAT fields mirror
 * NAV Online Számla v3 `vatRate`: exactly one of [vatPercentage], [vatExemptionCase],
 * [vatOutOfScopeCase] or [domesticReverseCharge] is normally set on a NAV invoice; a PDF read by
 * Claude may have none of them, which the classifier treats as unknown, never as zero VAT.
 */
data class InvoiceItemFacts(
    val id: String,
    val netAmount: Money,
    /** VAT actually charged on this line (Hungarian or foreign). */
    val vatAmount: Money,
    /** Hungarian VAT rate as a fraction (0.27), when the line carries one. */
    val vatPercentage: BigDecimal? = null,
    /** NAV vatExemption case: AAM, TAM, KBAET, KBAUK, EAM, NAM. */
    val vatExemptionCase: String? = null,
    /** NAV vatOutOfScope case: ATK, EUFAD37, EUFADE, EUE, HO. */
    val vatOutOfScopeCase: String? = null,
    /** NAV vatDomesticReverseCharge (Áfa tv. 142. §). */
    val domesticReverseCharge: Boolean = false,
    val supplyKind: SupplyKind = SupplyKind.UNKNOWN,
    /** NAV advanceIndicator: the line is an advance (előleg). */
    val advance: Boolean = false,
    /** HUF net and VAT as printed on the invoice (Áfa tv. 172. §; NAV lineNetAmountHUF, vatAmountHUF). */
    val netAmountHuf: Money? = null,
    val vatAmountHuf: Money? = null,
    val description: String? = null,
)

/**
 * The facts of one invoice the classifiers need, independent of where they came from: the app fills
 * it from NAV Online Számla data or from a PDF read by Claude. Countries are ISO 3166 alpha-2 codes.
 */
data class InvoiceFacts(
    /** Stable id in the app (not the invoice number, which two suppliers may share). */
    val id: String,
    /** Invoice number as printed. */
    val number: String,
    val direction: InvoiceDirection,
    /** The other party: supplier on an INBOUND invoice, customer on an OUTBOUND one. */
    val partnerName: String,
    /** The partner the invoice is linked to in the app; its decisions apply whatever the invoice prints. */
    val partnerId: String? = null,
    val partnerCountry: String?,
    val partnerHuTaxNumber: String?,
    val partnerCommunityVatNumber: String?,
    /** For OUTBOUND invoices: NAV customerVatStatus of the customer; null when unknown (e.g. a PDF). */
    val customerVatStatus: CustomerVatStatus?,
    val issueDate: LocalDate,
    /**
     * Teljesítés (Áfa tv. 55–58. §). For an advance invoice this is the day the advance was paid
     * (59. § (1)); for a periodic settlement the 58. § date.
     */
    val taxPointDate: LocalDate,
    val paymentDueDate: LocalDate?,
    /** Every item amount is in this currency; the app resolves the printed code before building the facts. */
    val currency: CurrencyCode,
    /** NAV periodicalSettlement: a 58. § periodic (időszakos elszámolású) invoice. */
    val periodicSettlement: Boolean = false,
    /** The supplier charged its own country's VAT (e.g. Irish 23%), which is never deductible in Hungary. */
    val foreignVatCharged: Boolean = false,
    /** Our own tax numbers as printed on the invoice: the Hungarian adószám and/or the közösségi adószám. */
    val ownTaxNumbersOnInvoice: Set<String> = emptySet(),
    val items: List<InvoiceItemFacts>,
) {
    val netTotal: Money get() = items.map { it.netAmount }.sum(currency)
    val vatTotal: Money get() = items.map { it.vatAmount }.sum(currency)
    val grossTotal: Money get() = netTotal + vatTotal

    /** Partner country: as given, else from the community VAT number, else HU when only a Hungarian tax number is known. */
    val resolvedPartnerCountry: String?
        get() =
            partnerCountry?.uppercase()
                ?: partnerCommunityVatNumber?.let(EuMemberStates::countryOfVatNumber)
                ?: partnerHuTaxNumber?.let { "HU" }
}

/** A Hungarian adószám's törzsszám: its first 8 digits, which identify the taxpayer. */
internal fun taxNumberBase(taxNumber: String): String = taxNumber.filter(Char::isDigit).take(TAX_NUMBER_BASE_DIGITS)

private const val TAX_NUMBER_BASE_DIGITS = 8

/** The taxpayer's own identifiers, to check that an invoice was made out to it (Áfa tv. 127. § (1)). */
data class OwnIdentity(
    /** Adószám, e.g. 12345678-1-42. */
    val huTaxNumber: String,
    /** Közösségi adószám, e.g. HU12345678; null while the taxpayer has none. */
    val communityVatNumber: String?,
) {
    private val taxIdDigits = taxNumberBase(huTaxNumber)

    /** Whether the Hungarian tax number (or its 8-digit core) is printed on the invoice. */
    fun huTaxNumberOn(invoice: InvoiceFacts): Boolean =
        invoice.ownTaxNumbersOnInvoice.any { printed ->
            !printed.trim().uppercase().startsWith("HU") && taxNumberBase(printed) == taxIdDigits
        }

    /** Whether the közösségi adószám is printed on the invoice. */
    fun communityVatNumberOn(invoice: InvoiceFacts): Boolean {
        val own = communityVatNumber?.let(EuMemberStates::normaliseVatNumber) ?: return false
        return invoice.ownTaxNumbersOnInvoice.any { EuMemberStates.normaliseVatNumber(it) == own }
    }
}
