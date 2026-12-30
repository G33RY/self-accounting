package hu.gergoimre.selfaccounting.nav.eafa.declaration

import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import java.math.BigDecimal
import java.time.LocalDate

/**
 * The reference of a self-check, correction or NAV-requested fix to the return it modifies (spec 2.4,
 * pp. 32–34): that return's `declarationProcessingId`, the 1-based index of this modification, and the
 * bar code of NAV's request when NAV asked for it.
 */
data class ModificationReference(
    val processingId: String,
    val index: Int,
    val barCode: String? = null,
)

/** `declarationInfo` of a monthly VAT return (`declarationType` and `declarationKind` are `NONE`). */
data class DeclarationHeader(
    val taxNumber: String,
    /** `MONTHLY`, `QUARTERLY` or `ANNUAL`, as NAV has the taxpayer registered. */
    val frequency: String,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val version: Int,
    /** `BASE`, `SELF_CHECK` or `CORRECTION`. */
    val method: String,
    val navCorrection: Boolean = false,
    val reference: ModificationReference? = null,
)

enum class PartnerStatus { DOMESTIC, OTHER, PRIVATE_PERSON }

/** `partnerInfo`: exactly one of the tax identifiers fits each status (spec pp. 57–59). */
data class AnalyticsPartner(
    val status: PartnerStatus,
    val name: String?,
    /** The 8-digit törzsszám of a DOMESTIC partner. */
    val taxNumber: String? = null,
    /** An OTHER partner's community VAT number with its country prefix. */
    val communityVatNumber: String? = null,
    val thirdStateTaxId: String? = null,
)

enum class PositionType { PAYABLE, DEDUCTIBLE, OTHER }

/** One `taxPosition`, raw forint amounts (spec p. 66); a limited deduction carries its rate and amount (pp. 67–69). */
data class AnalyticsPosition(
    val type: PositionType,
    val base: BigDecimal,
    val amount: BigDecimal,
    val deductionRate: BigDecimal? = null,
    val deductionAmount: BigDecimal? = null,
)

/** One `vatAnalyticsItem` with one tax code; the writer numbers the lines from 1. */
data class AnalyticsItem(
    val sourceDocumentId: String,
    val issueDate: LocalDate,
    val taxpointDate: LocalDate,
    val partner: AnalyticsPartner,
    val standardTaxCode: String,
    val positions: List<AnalyticsPosition>,
    val ownTaxCode: String? = null,
)

/**
 * The 04 sheet of a self-check (`selfCheckAttachment`, spec pp. 77, 2696–2800), amounts in thousand
 * forints. [allowanceBase] and [allowanceAmount] stay empty when no surcharge is due.
 */
data class SelfCheckSheet(
    val repeated: Boolean,
    val allowanceBase: Long?,
    val allowanceAmount: Long?,
    val liabilityGrowth: Long,
    val liabilityReduction: Long?,
)

/** A whole VAT return as eÁFA receives it (`earData.xsd`, `VatDeclarationData`). */
data class VatDeclarationDocument(
    val header: DeclarationHeader,
    val items: List<AnalyticsItem>,
    val summary: DeclarationSummaryFigures,
    /** Only for a self-check: the summary of the version it modifies (spec p. 69). */
    val originalSummary: DeclarationSummaryFigures? = null,
    val selfCheck: SelfCheckSheet? = null,
)

/** `statementInfo` of an A60 (spec pp. 114–117); a sole trader names themself by adóazonosító jel and name. */
data class StatementHeader(
    /** The own community VAT number without `HU`. */
    val vatIdentificationNumber: String,
    /** `BASE` or `CORRECTION`. */
    val method: String,
    val frequency: String,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val version: Int,
    val taxIdentificationNumber: String? = null,
    val surname: String? = null,
    val firstName: String? = null,
    val reference: ModificationReference? = null,
)

enum class StatementCategory { DELETE, NEW }

/** Why a correction line deletes or replaces an earlier one (spec p. 136). */
data class CorrectionReasons(
    val taxIdOrCountryCode: Boolean? = null,
    val amount: Boolean? = null,
    val periodDate: Boolean? = null,
)

/** One `sourceDocumentItem` behind an A60 line, its tax base in forints (spec p. 140). */
data class StatementSourceDocument(
    val sourceDocumentId: String,
    val standardTaxCode: String,
    val taxBase: BigDecimal,
    val taxBaseInInvoiceCurrency: BigDecimal? = null,
    val currency: String? = null,
)

/** One partner line of sheet 03 or 04, its value in thousand forints. */
data class StatementServiceLine(
    val countryCode: String,
    /** The partner's VAT number without its country code; `0` when unknown (spec p. 130). */
    val vatNumber: String,
    val valueThousands: Long,
    val category: StatementCategory? = null,
    val reasons: CorrectionReasons? = null,
    val sourceDocuments: List<StatementSourceDocument> = emptyList(),
)

/** A whole A60 as eÁFA receives it (`statementData.xsd`): sheets 03 (services supplied) and 04 (received). */
data class StatementDocument(
    val header: StatementHeader,
    val servicesSupplied: List<StatementServiceLine>,
    val servicesReceived: List<StatementServiceLine>,
)
