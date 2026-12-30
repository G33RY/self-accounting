package hu.gergoimre.selfaccounting.core.partner

import hu.gergoimre.selfaccounting.core.classify.EuMemberStates
import hu.gergoimre.selfaccounting.core.classify.NameKey
import java.time.LocalDate
import java.util.Locale

/**
 * How a partner is known. The strong kinds name exactly one legal entity; a name and a VAT group
 * number can be shared (a group's members all report the group's number, Áfa tv. 8/A. §).
 */
enum class IdentifierKind(
    val strong: Boolean,
) {
    /** A Hungarian adószám's törzsszám, also from a `HU` + 8-digit EU VAT number. */
    HU_TAX(true),

    /** The number of a Hungarian VAT group a member invoices under; the member is known by its own [HU_TAX]. */
    HU_VAT_GROUP(false),

    /** Another member state's VAT number, prefix included (Greece keeps `EL`). */
    EU_VAT(true),

    /** A tax id outside the EU VAT system, with its country: `US:123456789`. */
    FOREIGN_TAX(true),

    /** A [NameKey] of a printed name, bank counterparty or card descriptor. */
    NAME(false),
}

/** One identity in its normal form; [value] is how it was first written, for display. */
data class PartnerIdentifier(
    val kind: IdentifierKind,
    val normalised: String,
    val value: String,
) {
    /** The same identity, whatever its spelling. */
    fun sameAs(other: PartnerIdentifier): Boolean = kind == other.kind && normalised == other.normalised
}

/** A party as an invoice prints it; any field may be missing. */
data class PrintedParty(
    val name: String?,
    val taxNumber: String? = null,
    val euVatNumber: String? = null,
    val country: String? = null,
    /** NAV `groupMemberTaxNumber`: the member's own adószám when [taxNumber] is its VAT group's. */
    val groupMemberTaxNumber: String? = null,
)

/** A live partner the resolution may link to, with every identifier it holds. */
data class PartnerCandidate(
    val id: String,
    val identifiers: Set<PartnerIdentifier>,
) {
    fun holds(identifier: PartnerIdentifier): Boolean = identifiers.any { it.sameAs(identifier) }
}

/** How an automatic link was made, shown to the owner ("matched by tax number", "matched by name"). */
enum class LinkBasis { IDENTIFIER, NAME }

/** What a printed party is: an existing partner, a new one, one of several, or nobody. */
sealed interface Resolution {
    /** Link [partnerId]; [added] are the party's identifiers the partner does not hold yet. */
    data class Link(
        val partnerId: String,
        val basis: LinkBasis,
        val added: List<PartnerIdentifier>,
        /** Partners that may be the same one: the owner is asked, never merged automatically. */
        val mergeSuggestions: List<String>,
    ) : Resolution

    /** A partner nobody holds yet, with every identifier of the party. */
    data class Create(
        val identifiers: List<PartnerIdentifier>,
        val mergeSuggestions: List<String>,
    ) : Resolution

    /** The name belongs to several partners: nothing is linked, the owner picks. */
    data class Ambiguous(
        val candidates: List<String>,
    ) : Resolution

    /** Neither a name nor a number: nothing to link. */
    data object Nobody : Resolution
}

/**
 * The one place that says who a printed party is (design §4): the normal forms of every identifier,
 * and which partner a party belongs to. Pure; the app looks the candidates up and stores the result.
 */
object PartnerIdentity {
    private const val TORZSSZAM_DIGITS = 8
    private val HU_ADOSZAM = Regex("\\d{8}(-?\\d-?\\d{2}|\\d{3})?")
    private val HU_EU_VAT = Regex("HU\\d{8}")

    /** The törzsszám of a Hungarian adószám in any shape (12345678-1-42, 11 or 8 digits, HU12345678); null otherwise. */
    fun huTax(raw: String?): String? {
        val compact = raw?.uppercase(Locale.ROOT)?.filter { it.isLetterOrDigit() || it == '-' } ?: return null
        val alphanumeric = compact.filter(Char::isLetterOrDigit)
        return when {
            HU_EU_VAT.matches(alphanumeric) -> alphanumeric.drop(2)
            HU_ADOSZAM.matches(compact) -> compact.filter(Char::isDigit).take(TORZSSZAM_DIGITS)
            else -> null
        }
    }

    /** A member state's VAT number other than Hungary's, normalised (`de 123 456 789` → `DE123456789`); null otherwise. */
    fun euVat(raw: String?): String? {
        val compact = raw?.let(EuMemberStates::normaliseVatNumber)?.takeIf { it.length > 2 } ?: return null
        if (compact.startsWith("HU")) return null
        if (EuMemberStates.countryOfVatNumber(compact) == null || compact.drop(2).none(Char::isDigit)) return null
        return compact
    }

    /** A foreign tax id with its country (`US:123456789`); null without a country or any digit. */
    fun foreignTax(
        raw: String?,
        country: String?,
    ): String? {
        val code = country?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 && it.all(Char::isLetter) } ?: return null
        val body = raw?.uppercase(Locale.ROOT)?.filter(Char::isLetterOrDigit)?.takeIf { it.any(Char::isDigit) } ?: return null
        return "$code:$body"
    }

    /** The [NameKey] of a name; null for a blank one. */
    fun name(raw: String?): String? = raw?.let(NameKey::of)?.takeIf { it.isNotEmpty() }

    /** The country an identifier names, when it names one. */
    fun countryOf(identifier: PartnerIdentifier): String? =
        when (identifier.kind) {
            IdentifierKind.HU_TAX, IdentifierKind.HU_VAT_GROUP -> "HU"
            IdentifierKind.EU_VAT -> EuMemberStates.countryOfVatNumber(identifier.normalised)
            IdentifierKind.FOREIGN_TAX -> identifier.normalised.substringBefore(':')
            IdentifierKind.NAME -> null
        }

    /** One identifier from what the owner typed for [kind]; null when it is not that kind's shape. */
    fun parse(
        kind: IdentifierKind,
        raw: String,
        country: String? = null,
    ): PartnerIdentifier? {
        val normalised =
            when (kind) {
                IdentifierKind.HU_TAX, IdentifierKind.HU_VAT_GROUP -> huTax(raw)
                IdentifierKind.EU_VAT -> euVat(raw)
                IdentifierKind.FOREIGN_TAX -> foreignTax(raw.substringAfter(':'), raw.substringBefore(':', country.orEmpty()))
                IdentifierKind.NAME -> name(raw)
            }
        return normalised?.let { PartnerIdentifier(kind, it, raw.trim()) }
    }

    /**
     * Every identifier of a printed party, strong ones first. A Hungarian-shaped number of a party in
     * another country is that country's id; a number with no recognisable shape and no country is
     * dropped, because it could collide with another country's id.
     */
    fun identifiersOf(party: PrintedParty): List<PartnerIdentifier> {
        val country =
            party.country
                ?.trim()
                ?.uppercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
        val hungarianOrUnknown = country == null || country == "HU"
        val member = party.groupMemberTaxNumber?.let { raw -> huTax(raw)?.let { PartnerIdentifier(IdentifierKind.HU_TAX, it, raw.trim()) } }
        val found =
            listOfNotNull(
                member,
                party.taxNumber?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    printedTaxNumber(
                        it,
                        hungarianOrUnknown,
                        member != null,
                        country,
                    )
                },
                // A VAT group's HU number is the group's: its member is known by its own number instead.
                party.euVatNumber
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && member == null }
                    ?.let(::printedEuVatNumber),
                party.name?.let { raw -> name(raw)?.let { PartnerIdentifier(IdentifierKind.NAME, it, raw.trim()) } },
            )
        return found.distinctBy { it.kind to it.normalised }.sortedBy { ORDER.indexOf(it.kind) }
    }

    private fun printedTaxNumber(
        printed: String,
        hungarianOrUnknown: Boolean,
        groupMember: Boolean,
        country: String?,
    ): PartnerIdentifier? {
        val hu = huTax(printed)?.takeIf { hungarianOrUnknown || printed.uppercase(Locale.ROOT).startsWith("HU") }
        val eu = euVat(printed)
        return when {
            hu != null && groupMember -> PartnerIdentifier(IdentifierKind.HU_VAT_GROUP, hu, printed)
            hu != null -> PartnerIdentifier(IdentifierKind.HU_TAX, hu, printed)
            eu != null -> PartnerIdentifier(IdentifierKind.EU_VAT, eu, printed)
            else -> foreignTax(printed, country)?.let { PartnerIdentifier(IdentifierKind.FOREIGN_TAX, it, printed) }
        }
    }

    /** A printed EU VAT number; one of no member state is too weak to identify anyone. */
    private fun printedEuVatNumber(printed: String): PartnerIdentifier? {
        val hu = huTax(printed)?.takeIf { EuMemberStates.normaliseVatNumber(printed).startsWith("HU") }
        val eu = euVat(printed)
        return when {
            hu != null -> PartnerIdentifier(IdentifierKind.HU_TAX, hu, printed)
            eu != null -> PartnerIdentifier(IdentifierKind.EU_VAT, eu, printed)
            else -> null
        }
    }

    /**
     * Who [party] is among [candidates], the live partners holding any of its identifiers (design
     * §4.2). Strong identifiers decide; a name links only when exactly one partner has it, and a
     * possible duplicate is only suggested, never merged.
     */
    fun resolve(
        party: PrintedParty,
        candidates: List<PartnerCandidate>,
    ): Resolution {
        val identifiers = identifiersOf(party)
        val strong = identifiers.filter { it.kind.strong }
        val name = identifiers.firstOrNull { it.kind == IdentifierKind.NAME }
        val byName = name?.let { n -> candidates.filter { it.holds(n) } }.orEmpty()
        val hits = strong.mapNotNull { id -> candidates.firstOrNull { it.holds(id) }?.let { id to it } }
        return when {
            identifiers.isEmpty() -> Resolution.Nobody
            hits.isNotEmpty() -> ResolutionSteps.byStrongHits(identifiers, hits)
            strong.isNotEmpty() -> ResolutionSteps.byNameWithNewNumber(identifiers, strong, byName)
            else -> ResolutionSteps.byNameAlone(identifiers, byName)
        }
    }

    private val ORDER =
        listOf(IdentifierKind.HU_TAX, IdentifierKind.HU_VAT_GROUP, IdentifierKind.EU_VAT, IdentifierKind.FOREIGN_TAX, IdentifierKind.NAME)

    /** A Hungarian tax number can be checked at NAV, so it wins a conflict; then the EU VAT number. */
    internal val STRONG_PRIORITY = listOf(IdentifierKind.HU_TAX, IdentifierKind.EU_VAT, IdentifierKind.FOREIGN_TAX)
}

/** The steps of [PartnerIdentity.resolve] (design §4.2). */
private object ResolutionSteps {
    /** Step 1: the party's strong identifiers are known; the Hungarian tax number's holder wins a conflict. */
    fun byStrongHits(
        identifiers: List<PartnerIdentifier>,
        hits: List<Pair<PartnerIdentifier, PartnerCandidate>>,
    ): Resolution.Link {
        val winner = hits.minBy { (id, _) -> PartnerIdentity.STRONG_PRIORITY.indexOf(id.kind) }.second
        val others = hits.map { it.second }.filter { it.id != winner.id }.distinctBy { it.id }
        val takenElsewhere = hits.filter { it.second.id != winner.id }.map { it.first }
        val added = identifiers.filter { id -> !winner.holds(id) && takenElsewhere.none { it.sameAs(id) } }
        return Resolution.Link(winner.id, LinkBasis.IDENTIFIER, added, others.map { it.id })
    }

    /**
     * Step 2: a number nobody holds. The one partner with the name gains it, unless it already holds
     * another number of the same kind: then it is another legal entity (a successor, perhaps).
     */
    fun byNameWithNewNumber(
        identifiers: List<PartnerIdentifier>,
        strong: List<PartnerIdentifier>,
        byName: List<PartnerCandidate>,
    ): Resolution {
        val holder = byName.singleOrNull() ?: return Resolution.Create(identifiers, emptyList())
        val conflicting = strong.any { id -> holder.identifiers.any { it.kind == id.kind } }
        return if (conflicting) {
            Resolution.Create(identifiers, listOf(holder.id))
        } else {
            Resolution.Link(holder.id, LinkBasis.IDENTIFIER, identifiers.filterNot(holder::holds), emptyList())
        }
    }

    /** Step 3: only a name; several holders are never guessed between. */
    fun byNameAlone(
        identifiers: List<PartnerIdentifier>,
        byName: List<PartnerCandidate>,
    ): Resolution =
        when (byName.size) {
            0 -> Resolution.Create(identifiers, emptyList())
            1 -> Resolution.Link(byName.single().id, LinkBasis.NAME, identifiers.filterNot(byName.single()::holds), emptyList())
            else -> Resolution.Ambiguous(byName.map { it.id })
        }
}

/** Where a partner's name or address came from, weakest first; the owner's own is never replaced automatically. */
enum class DataSource(
    val strength: Int,
) {
    BANK(1),
    CLAUDE(2),
    SEED(2),
    NAV(3),
    NAV_TAXPAYER(4),
    OWNER(5),
}

/** A value's source and the date it was true on (the invoice's issue date, the day of a NAV lookup). */
data class Observed(
    val source: DataSource,
    val asOf: LocalDate?,
)

/** Which reading of a partner's name or address stands (design §4.2 step 4). */
object MasterData {
    /**
     * Whether [new] replaces [current]: the owner's own value always, otherwise only one from a
     * source at least as strong that is not older, and never over the owner's own.
     */
    fun replaces(
        new: Observed,
        current: Observed?,
    ): Boolean {
        if (current == null || new.source == DataSource.OWNER) return true
        if (current.source == DataSource.OWNER) return false
        if (new.source.strength != current.source.strength) return new.source.strength > current.source.strength
        return current.asOf == null || (new.asOf != null && new.asOf >= current.asOf)
    }
}
