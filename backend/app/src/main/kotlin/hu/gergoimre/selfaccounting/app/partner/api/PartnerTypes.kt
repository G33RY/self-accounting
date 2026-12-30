package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.LinkBasis
import hu.gergoimre.selfaccounting.core.partner.PrintedParty
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** A postal address as a source gave it; any part may be missing. */
data class PostalAddress(
    val countryCode: String? = null,
    val postalCode: String? = null,
    val city: String? = null,
    val street: String? = null,
) {
    fun hasAnyPart(): Boolean = listOf(countryCode, postalCode, city, street).any { !it.isNullOrBlank() }
}

enum class PartnerKind { BUSINESS, PRIVATE_PERSON, OWN_ACCOUNT, UNKNOWN }

/** Which side of the owner's trade a partner is on: the owner sells to it, or buys from it. */
enum class TradeDirection { SALE, PURCHASE }

/**
 * Where the NAV taxpayer lookup of a Hungarian tax number stands. [NAV_NOT_SET_UP] is never stored:
 * a waiting lookup reads so while NAV is not configured, and is made once it is.
 */
enum class TaxpayerLookup { PENDING, FOUND, INVALID, GAVE_UP, NAV_NOT_SET_UP }

/** A party as a document printed it, with where it came from and the day it was true on (the issue date). */
data class ObservedParty(
    val party: PrintedParty,
    val seenOn: LocalDate?,
    val origin: DataSource,
    val address: PostalAddress? = null,
    /** Read by Claude and confirmed by nobody: a partner it creates disappears again once nothing uses it. */
    val provisional: Boolean = false,
    /** NAV reported it or the owner confirmed it: a provisional partner it links to stays. */
    val confirmed: Boolean = false,
    /** The kind of a partner the party makes when nobody holds it yet. */
    val kindIfNew: PartnerKind = PartnerKind.BUSINESS,
)

/** Who a party is: [partnerId] linked by [basis], or nobody; [candidates] when its name is several partners'. */
data class PartnerResolution(
    val partnerId: PartnerId?,
    val basis: LinkBasis?,
    val candidates: List<PartnerId> = emptyList(),
) {
    companion object {
        val NOBODY = PartnerResolution(null, null)
    }
}

/** A partner named for the owner. */
data class PartnerRef(
    val id: PartnerId,
    val displayName: String,
    val kind: PartnerKind,
)

data class PartnerIdentifierView(
    val id: UUID,
    val kind: IdentifierKind,
    @field:Schema(description = "As first seen") val value: String,
    val normalised: String,
    val origin: DataSource,
    val firstSeen: LocalDate?,
    val lastSeen: LocalDate?,
)

data class PartnerDecisionView(
    val field: DecisionField,
    @field:Schema(description = "An enum name, a decimal fraction, or true / false") val value: String,
    val note: String?,
    val decidedBy: String,
    val decidedAt: OffsetDateTime,
)

/** One address the partner was seen with, newest first. */
data class AddressReading(
    val address: PostalAddress,
    val source: DataSource,
    val asOf: LocalDate?,
)

/** An open "is this the same partner?" question about this partner and [partner]. */
data class MergeSuggestion(
    val questionId: QuestionId,
    val partner: PartnerRef,
)

data class PartnerDetail(
    val id: PartnerId,
    val displayName: String,
    val nameSource: DataSource,
    val kind: PartnerKind,
    val country: String?,
    val address: PostalAddress?,
    val addressSource: DataSource?,
    val addressAsOf: LocalDate?,
    val addressHistory: List<AddressReading>,
    val note: String?,
    @field:Schema(description = "Created from a reading nobody confirmed; removed once nothing uses it") val provisional: Boolean,
    @field:Schema(description = "Set on a merged partner: the partner it became part of") val mergedInto: PartnerId?,
    val taxpayerLookup: TaxpayerLookup?,
    val taxpayerCheckedAt: OffsetDateTime?,
    val identifiers: List<PartnerIdentifierView>,
    val decisions: List<PartnerDecisionView>,
    val mergeSuggestions: List<MergeSuggestion>,
    @field:Schema(description = "Grows with every change; send it back as If-Match when writing the partner")
    val version: Int,
)

/**
 * The partner's figures of the year so far, in HUF: the sum of the invoices whose forint amount is
 * known; null where it has none. An invoice whose forint amount is not known yet is left out of the
 * sum, never counted as zero, and counted in the matching `…Unconverted`.
 */
data class YearToDate(
    val salesNet: Money?,
    @field:Schema(description = "Sales invoices left out of salesNet: their forint amount is not known yet")
    val salesUnconverted: Int,
    val purchasesGross: Money?,
    @field:Schema(description = "Purchase invoices left out of purchasesGross: their forint amount is not known yet")
    val purchasesUnconverted: Int,
)

/** The year's largest partners of one direction, by the invoices whose forint amount is known. */
data class TopPartners(
    val partners: List<PartnerSummary>,
    @field:Schema(description = "The year's invoices of this direction left out of the ranking: their forint amount is not known yet")
    val unconverted: Int,
)

data class PartnerSummary(
    val id: PartnerId,
    val displayName: String,
    val kind: PartnerKind,
    val country: String?,
    @field:Schema(description = "The Hungarian törzsszám, when the partner has one") val taxNumber: String?,
    val euVatNumber: String?,
    val roles: Set<TradeDirection>,
    val invoiceCount: Int,
    val lastInvoiceDate: LocalDate?,
    val yearToDate: YearToDate,
    val provisional: Boolean,
    val mergeSuggestions: Int,
)

data class IdentifierInput(
    val kind: IdentifierKind,
    @field:Schema(description = "As written; FOREIGN_TAX as <country>:<id> or with the partner's country") val value: String,
)

data class PartnerCreate(
    val displayName: String,
    val kind: PartnerKind = PartnerKind.BUSINESS,
    val country: String? = null,
    val identifiers: List<IdentifierInput> = emptyList(),
)

/** A null field leaves the stored value unchanged. */
data class PartnerPatch(
    val displayName: String? = null,
    val kind: PartnerKind? = null,
    val country: String? = null,
    val address: PostalAddress? = null,
    val note: String? = null,
)

data class DecisionsUpdate(
    @field:Schema(
        description =
            "The fields to set, each to an enum name, a decimal fraction (DEDUCTIBLE_SHARE) or true / false " +
                "(REVENUE_IN_FULL); a field given as null is cleared, a field left out is kept",
    )
    val decisions: Map<DecisionField, String?>,
    val note: String? = null,
)

enum class MergeSide { SURVIVOR, ABSORBED }

data class MergeRequest(
    val absorbedId: UUID,
    @field:Schema(description = "The absorbed partner's version the owner saw") val absorbedVersion: Int,
    @field:Schema(description = "For each decision both partners set differently, whose value stays")
    val keep: Map<DecisionField, MergeSide> = emptyMap(),
)

data class SplitRequest(
    val displayName: String,
    @field:Schema(description = "Invoices of this partner to move to the new one") val invoiceIds: List<UUID> = emptyList(),
    @field:Schema(description = "Identifiers of this partner to move to the new one") val identifierIds: List<UUID> = emptyList(),
)

/** The NAV taxpayer register's answer for a törzsszám. */
data class TaxpayerRecord(
    /** False when NAV says the number is not valid; null when NAV did not say. */
    val valid: Boolean?,
    val name: String?,
    val address: PostalAddress?,
)
