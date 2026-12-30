package hu.gergoimre.selfaccounting.app.reference.internal

import hu.gergoimre.selfaccounting.app.invoice.api.FxRateSource
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.core.rules.Certainty
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate

@Schema(description = "The fixed lists the forms choose from, as codes; the frontend names them in the owner's language.")
data class ReferenceLists(
    @field:Schema(
        description =
            "Every ISO 4217 code the currency check accepts: COMMON (HUF, EUR, USD), " +
                "MNB (the other MNB-quoted ones, in config order), OTHER (by code)",
    )
    val currencies: List<CurrencyChoice>,
    @field:Schema(
        description = "Every ISO 3166-1 alpha-2 country: HOME (HU), EU (the other member states, Greece as GR), OTHER, each by code",
    )
    val countries: List<CountryChoice>,
    val vatRates: VatRates,
    @field:Schema(description = "The átalány cost ratios allowed in each tax year of the rule book, the general one first")
    val costRatios: List<CostRatios>,
    @field:Schema(description = "The VAT treatments a line of an inbound or outbound invoice may have; UNSUPPORTED (decide later) last")
    val vatTreatments: Map<InvoiceDirection, List<VatTreatment>>,
    val fxRateSources: List<FxRateSource>,
    val activityCodes: ListLink,
    val settlements: ListLink,
)

enum class CurrencyGroup { COMMON, MNB, OTHER }

data class CurrencyChoice(
    val code: String,
    @field:Schema(description = "Minor-unit digits (HUF 0, EUR 2); null for a code without one (e.g. gold, XAU)")
    val decimals: Int?,
    @field:Schema(description = "MNB publishes a rate for it (HUF needs none); otherwise the owner enters the rate")
    val mnbQuoted: Boolean,
    val group: CurrencyGroup,
)

enum class CountryGroup { HOME, EU, OTHER }

data class CountryChoice(
    val code: String,
    val eu: Boolean,
    val group: CountryGroup,
)

enum class VatRateKind {
    /** A Hungarian rate. */
    RATE,

    /** No rate on the line: exempt, reverse charged or out of scope. */
    NO_RATE,

    /** Another rate, typed: a foreign invoice prints its own country's rate. */
    OTHER,
}

data class VatRateChoice(
    val kind: VatRateKind,
    @field:Schema(description = "The rate as an exact decimal fraction (0.27) for RATE; null otherwise")
    val value: String? = null,
)

data class VatRates(
    val options: List<VatRateChoice>,
    val source: String,
    val certainty: Certainty,
)

data class CostRatios(
    val year: Int,
    @field:Schema(description = "Exact decimal fractions (0.45)")
    val values: List<String>,
    val source: String,
    val certainty: Certainty,
)

@Schema(description = "A long list served on its own address, loaded only by the form that needs it")
data class ListLink(
    val url: String,
    val edition: String,
    val asOf: LocalDate,
    val source: String,
)

data class ActivityCode(
    @field:Schema(description = "The 4-digit class without its dot (62.10 is 6210)")
    val code: String,
    val nameHu: String,
    val nameEn: String,
)

data class ActivityCodes(
    val edition: String,
    @field:Schema(description = "When this edition came into force")
    val asOf: LocalDate,
    val source: String,
    val items: List<ActivityCode>,
)

data class Settlement(
    @field:Schema(description = "The KSH settlement code (5 digits)")
    val kshCode: String,
    val name: String,
    val county: String,
)

data class Settlements(
    val edition: String,
    @field:Schema(description = "The gazetteer's state date")
    val asOf: LocalDate,
    val source: String,
    val items: List<Settlement>,
)
