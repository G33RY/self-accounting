package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.PartnerKind
import hu.gergoimre.selfaccounting.core.classify.NameKey
import hu.gergoimre.selfaccounting.core.classify.PartnerKeys
import hu.gergoimre.selfaccounting.core.partner.DataSource
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.partner.IdentifierKind
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentifier
import hu.gergoimre.selfaccounting.core.partner.PartnerIdentity
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal
import java.time.OffsetDateTime

/** One `supplier_memory` row, the store of the owner's decisions before partners. */
data class SupplierMemoryRow(
    val key: String,
    val partnerName: String?,
    val bankCategory: String?,
    val vatTreatment: String?,
    val supplyKind: String?,
    val deductibleShare: BigDecimal?,
    val aliasOf: String?,
    val note: String?,
    val revenueInFull: Boolean,
    val decidedBy: String,
    val decidedAt: OffsetDateTime,
)

/** A decided field as converted, with who decided it and when, unchanged. */
data class ConvertedDecision(
    val value: String,
    val note: String?,
    val decidedBy: String,
    val decidedAt: OffsetDateTime,
)

/** A partner the conversion makes. */
data class ConvertedPartner(
    val displayName: String,
    val nameSource: DataSource,
    val kind: PartnerKind,
    val identifiers: List<Pair<PartnerIdentifier, DataSource>>,
    val decisions: Map<DecisionField, ConvertedDecision>,
)

/**
 * Turns the old supplier memory into partners (design §5, §10.2) so every invoice and bank row finds
 * the same decision as before: a key becomes an identifier, a VAT treatment the decision of its
 * direction, `alias_of` another name of the partner the target name belongs to. Two rows become one
 * partner only where no decision differs; otherwise the rows stay separate partners, because a
 * merged partner would answer one of them differently. Pure: the caller stores the result.
 */
object SupplierMemoryConversion {
    fun convert(
        rows: List<SupplierMemoryRow>,
        seedActor: (String) -> Boolean,
    ): List<ConvertedPartner> {
        val plain = rows.filter { it.aliasOf == null }
        val names = plain.filter { it.key.startsWith(PartnerKeys.NAME_PREFIX) }.associateBy { it.key.removePrefix(PartnerKeys.NAME_PREFIX) }
        val usedNames = mutableSetOf<String>()
        val partners = strongPartners(plain.filter { !it.key.startsWith(PartnerKeys.NAME_PREFIX) }, names, usedNames, seedActor)
        for ((nameKey, row) in names.filterKeys { it !in usedNames }) {
            partners += Building.of(row, seedActor).also { it.addName(nameKey, row.partnerName, source(row, seedActor)) }
        }
        rows.filter { it.aliasOf != null }.forEach { addAlias(it, partners, seedActor) }
        return partners.map { it.build() }
    }

    /**
     * One partner per tax number (a HUTAX row and an EUVAT row of the same törzsszám are one), joined
     * by the name row of its name when no decision differs; the names it took are added to [usedNames].
     */
    private fun strongPartners(
        rows: List<SupplierMemoryRow>,
        names: Map<String, SupplierMemoryRow>,
        usedNames: MutableSet<String>,
        seedActor: (String) -> Boolean,
    ): MutableList<Building> =
        rows
            .groupBy(::strongIdentifier)
            .map { (identifier, group) ->
                // The HUTAX row was tried before the EUVAT one for the same törzsszám, so it wins a difference.
                val ordered = group.sortedBy { if (it.key.startsWith("HUTAX:")) 0 else 1 }
                val building = Building.of(ordered.first(), seedActor)
                ordered.drop(1).forEach { building.fillFrom(decisionsOf(it)) }
                // A key no tax number can be read from keeps its decisions on a partner of its name, never dropped.
                identifier?.let { building.identifiers += it to source(ordered.first(), seedActor) }
                ordered.firstNotNullOfOrNull { it.partnerName }?.let(PartnerIdentity::name)?.let { nameKey ->
                    val named = names[nameKey]
                    if (named == null) {
                        building.addName(nameKey, ordered.first().partnerName, DataSource.BANK)
                    } else if (building.agreesWith(decisionsOf(named))) {
                        building.fillFrom(decisionsOf(named))
                        building.addName(nameKey, named.partnerName, source(named, seedActor))
                        usedNames += nameKey
                    }
                    // Otherwise the name's own decision differs: the name stays its own partner, as it was its own key.
                }
                building
            }.toMutableList()

    /** An `alias_of` row becomes another name of the partner holding its target name, unless their decisions differ. */
    private fun addAlias(
        alias: SupplierMemoryRow,
        partners: MutableList<Building>,
        seedActor: (String) -> Boolean,
    ) {
        val aliasKey = alias.key.removePrefix(PartnerKeys.NAME_PREFIX)
        val target = checkNotNull(alias.aliasOf)
        val holder = partners.firstOrNull { it.holdsName(target) }
        val own = decisionsOf(alias)
        when {
            holder != null && holder.agreesWith(own) -> {
                holder.fillFrom(own)
                holder.addName(aliasKey, alias.partnerName, DataSource.BANK)
            }

            holder != null -> {
                partners += Building.of(alias, seedActor).also { it.addName(aliasKey, alias.partnerName, DataSource.BANK) }
            }

            else -> {
                // Nobody has the target name: the alias row is the partner, known by both names, so payments still match.
                partners +=
                    Building.of(alias, seedActor, displayName = target).also {
                        it.addName(target, target, DataSource.BANK)
                        it.addName(aliasKey, alias.partnerName, DataSource.BANK)
                    }
            }
        }
    }

    private fun strongIdentifier(row: SupplierMemoryRow): PartnerIdentifier? {
        val value = row.key.substringAfter(':')
        return when {
            row.key.startsWith("HUTAX:") -> {
                PartnerIdentity.huTax(value)?.let { PartnerIdentifier(IdentifierKind.HU_TAX, it, value) }
            }

            row.key.startsWith("EUVAT:") -> {
                PartnerIdentity.huTax(value)?.let { PartnerIdentifier(IdentifierKind.HU_TAX, it, value) }
                    ?: PartnerIdentity.euVat(value)?.let { PartnerIdentifier(IdentifierKind.EU_VAT, it, value) }
            }

            else -> {
                null
            }
        }
    }

    private fun source(
        row: SupplierMemoryRow,
        seedActor: (String) -> Boolean,
    ) = if (seedActor(row.decidedBy)) DataSource.SEED else DataSource.BANK

    /** The row's decided fields, the treatment under its direction (an UNSUPPORTED one under both). */
    fun decisionsOf(row: SupplierMemoryRow): Map<DecisionField, ConvertedDecision> {
        fun decided(value: String) = ConvertedDecision(value, row.note, row.decidedBy, row.decidedAt)
        val treatment = row.vatTreatment?.let(VatTreatment::valueOf)
        return buildMap {
            if (treatment?.inbound == true) put(DecisionField.VAT_TREATMENT_INBOUND, decided(treatment.name))
            if (treatment?.outbound == true) put(DecisionField.VAT_TREATMENT_OUTBOUND, decided(treatment.name))
            row.supplyKind?.let { put(DecisionField.SUPPLY_KIND, decided(it)) }
            row.deductibleShare?.let { put(DecisionField.DEDUCTIBLE_SHARE, decided(it.stripTrailingZeros().toPlainString())) }
            row.bankCategory?.let { put(DecisionField.BANK_CATEGORY, decided(it)) }
            if (row.revenueInFull) put(DecisionField.REVENUE_IN_FULL, decided("true"))
        }
    }

    private class Building(
        val displayName: String,
        val nameSource: DataSource,
        val kind: PartnerKind,
        val decisions: MutableMap<DecisionField, ConvertedDecision>,
    ) {
        val identifiers = mutableListOf<Pair<PartnerIdentifier, DataSource>>()

        fun holdsName(nameKey: String) = identifiers.any { (i, _) -> i.kind == IdentifierKind.NAME && i.normalised == nameKey }

        fun addName(
            nameKey: String,
            printed: String?,
            origin: DataSource,
        ) {
            if (!holdsName(nameKey)) identifiers += PartnerIdentifier(IdentifierKind.NAME, nameKey, printed ?: nameKey) to origin
        }

        fun agreesWith(other: Map<DecisionField, ConvertedDecision>) =
            other.all { (field, d) ->
                decisions[field]?.let { it.value == d.value }
                    ?: true
            }

        fun fillFrom(other: Map<DecisionField, ConvertedDecision>) = other.forEach { (field, d) -> decisions.putIfAbsent(field, d) }

        fun build() = ConvertedPartner(displayName, nameSource, kind, identifiers.toList(), decisions.toMap())

        companion object {
            fun of(
                row: SupplierMemoryRow,
                seedActor: (String) -> Boolean,
                displayName: String? = null,
            ) = Building(
                displayName = displayName ?: row.partnerName?.trim()?.takeIf { it.isNotEmpty() } ?: row.key.substringAfter(':'),
                nameSource = if (seedActor(row.decidedBy)) DataSource.SEED else DataSource.BANK,
                kind = if (row.bankCategory == "OWN_TRANSFER") PartnerKind.OWN_ACCOUNT else PartnerKind.BUSINESS,
                decisions = decisionsOf(row).toMutableMap(),
            )
        }
    }

    /** The [NameKey] of a converted name, for the partner's sort key. */
    fun nameKey(displayName: String): String = NameKey.of(displayName).ifEmpty { displayName.uppercase() }
}
