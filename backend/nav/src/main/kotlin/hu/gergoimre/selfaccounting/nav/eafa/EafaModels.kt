package hu.gergoimre.selfaccounting.nav.eafa

import hu.gergoimre.selfaccounting.nav.common.NavCredentials
import hu.gergoimre.selfaccounting.nav.common.NavHttpConfig
import hu.gergoimre.selfaccounting.nav.common.NavSoftware
import hu.gergoimre.selfaccounting.nav.common.NavValidationMessage
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDigest
import java.math.BigDecimal
import java.net.URI
import java.time.LocalDate

data class EafaConfig(
    /** Up to and including `/analyticsService/v2`, e.g. [TEST_BASE_URL]. */
    val baseUrl: URI,
    /** The same technical user as Online Számla; it needs the eÁFA M2M rights in ONYA. */
    val credentials: NavCredentials,
    val software: NavSoftware,
    val http: NavHttpConfig = NavHttpConfig(),
    /**
     * `header/requestVersion`. The eÁFA spec (v2.4, BasicHeaderType) says the only accepted value is
     * "1.0", although the service path is `/v2`; configurable in case NAV moves on.
     */
    val requestVersion: String = "1.0",
) {
    companion object {
        val TEST_BASE_URL: URI = URI("https://api-test.eafa.nav.gov.hu/analyticsService/v2")
        val PRODUCTION_BASE_URL: URI = URI("https://api.eafa.nav.gov.hu/analyticsService/v2")
    }
}

/** The VAT tax-code catalogue (adókód katalógus) in force on one tax-point date. */
data class TaxCodeCatalog(
    val validFrom: LocalDate?,
    val validTo: LocalDate?,
    val taxCodes: List<TaxCode>,
)

data class TaxCode(
    /** NAV's standard tax code, e.g. the code eÁFA assigns to an invoice line. */
    val standardTaxCode: String,
    val transactionCode: String?,
    /** The declaration sub-sheet (melléklap) this code makes mandatory, e.g. `VAT_SHEET_A88`; null when none. */
    val mandatorySubpage: String?,
    val payable: Boolean,
    val deductible: Boolean,
    /** Description per language (`HU`, `EN`, `DE`). */
    val descriptions: Map<String, String>,
    /** The 65 declaration lines this code feeds, with the field each amount goes to. */
    val declarationLines: List<DeclarationLine>,
)

data class DeclarationLine(
    val lineNumber: Int,
    val fields: List<DeclarationField>,
)

/**
 * [type] is NAV's FieldTypeType: NET_AMOUNT, VAT_AMOUNT, QUANTITY, CORRECTED_VAT_AMOUNT, REVERSED_VAT_AMOUNT, IND_REP_VAT_AMOUNT or
 * OTHER.
 */
data class DeclarationField(
    val fieldId: String,
    val type: String?,
)

/**
 * What eÁFA derived from one Online Számla invoice: its tax codes (per invoice, or per line when asked)
 * and the VAT-relevant warnings. [invoice] is null when eÁFA does not know the invoice.
 */
data class InvoiceTaxCodes(
    val invoice: InvoiceDigest?,
    val taxCodes: List<InvoiceTaxCode>,
    val warnings: List<NavValidationMessage>,
)

data class InvoiceTaxCode(
    val standardTaxCode: String,
    val lineNumber: Int?,
    val positions: List<TaxPosition>,
)

/** [type] is PAYABLE, DEDUCTIBLE or OTHER. */
data class TaxPosition(
    val type: String,
    val taxBase: BigDecimal?,
    val taxAmount: BigDecimal?,
    val deductionRate: BigDecimal?,
    val deductionAmount: BigDecimal?,
)

/** One declaration (VAT_DECLARATION) or statement (A60) submitted through eÁFA M2M. */
data class SubmittedDeclaration(
    val processingId: String,
    /** `VAT_DECLARATION` or `A60`. */
    val schema: String,
    val periodStart: LocalDate?,
    val periodEnd: LocalDate?,
    val version: Int?,
    /** For VAT declarations: `declarationType`/`declarationKind` as NAV names them; null for A60. */
    val declarationType: String?,
    val declarationKind: String?,
    val originalRequestVersion: String?,
)
