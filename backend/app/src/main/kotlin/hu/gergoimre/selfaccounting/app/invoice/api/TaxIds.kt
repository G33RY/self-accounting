package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.app.invoice.internal.IdentifierChecks
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.settings.api.OwnTaxNumber
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/**
 * What a printed tax identifier is, by its shape alone: a Hungarian adószám (12345678-1-42, its 11
 * digits, or the 8-digit törzsszám), or an EU VAT number (a member state's prefix, HU included, and
 * a body with digits). Anything else is unrecognised.
 */
object PrintedTaxIds {
    enum class Kind { HU_TAX_NUMBER, EU_VAT_NUMBER, UNRECOGNISED }

    private val HU_TAX_NUMBER = Regex("\\d{8}(-\\d-\\d{2}|\\d{3})?")

    fun kind(raw: String): Kind {
        val spaced = raw.trim().replace(" ", "")
        if (HU_TAX_NUMBER.matches(spaced)) return Kind.HU_TAX_NUMBER
        val compact = euCompact(raw)
        if (compact.length > 2 && compact.take(2) in IdentifierChecks.EU_VAT_PREFIXES &&
            compact.drop(2).any(Char::isDigit)
        ) {
            return Kind.EU_VAT_NUMBER
        }
        return Kind.UNRECOGNISED
    }

    /** An EU VAT number as VIES writes it: upper case, no spaces, dots or dashes (HU12345676). */
    fun euCompact(raw: String): String = raw.uppercase().filter { it.isLetterOrDigit() || it == '+' || it == '*' }

    /** One party's identifiers, sorted by shape. */
    data class Routed(
        val huTaxNumber: String?,
        val euVatNumber: String?,
        val unrecognised: List<String>,
    ) {
        /**
         * The value for the invoice's tax-number field: the Hungarian adószám, else an unrecognised
         * number (a foreign tax id stays visible, and the checks judge it by the party's country).
         */
        val taxNumberField: String? get() = huTaxNumber ?: unrecognised.firstOrNull()
    }

    /**
     * Sorts every number printed for one party by shape. When both a Hungarian adószám and an EU VAT
     * number are printed, both are kept; of two of the same kind the first counts.
     */
    fun route(printed: List<String?>): Routed {
        val values = printed.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct()
        val byKind = values.groupBy(::kind)
        return Routed(
            huTaxNumber = byKind[Kind.HU_TAX_NUMBER]?.firstOrNull(),
            euVatNumber = byKind[Kind.EU_VAT_NUMBER]?.firstOrNull()?.let(::euCompact),
            unrecognised = byKind[Kind.UNRECOGNISED].orEmpty(),
        )
    }
}

/**
 * The owner's identifiers ([taxNumber] from NAV_TAX_NUMBER or Settings, [euVatNumber] from OWN_EU_VAT_NUMBER),
 * recognised however an invoice prints them: the adószám, its törzsszám, or HU + törzsszám (the
 * Hungarian közösségi adószám is always that), in either field.
 */
class OwnNumbers(
    taxNumber: String,
    euVatNumber: String?,
) {
    /** The owner's törzsszám; null while the tax number is not set. */
    val base: String? = InvoiceKeys.taxNumberBase(taxNumber)

    private val euVat: String? = euVatNumber?.takeIf { it.isNotBlank() }?.let(PrintedTaxIds::euCompact)

    val known: Boolean get() = base != null || euVat != null

    /** Whether one printed number is one of the owner's. */
    fun isOwn(printed: String?): Boolean {
        if (printed.isNullOrBlank()) return false
        return when (PrintedTaxIds.kind(printed)) {
            PrintedTaxIds.Kind.HU_TAX_NUMBER -> InvoiceKeys.taxNumberBase(printed).let { it != null && (it == base || "HU$it" == euVat) }
            PrintedTaxIds.Kind.EU_VAT_NUMBER -> PrintedTaxIds.euCompact(printed).let { it == euVat || (base != null && it == "HU$base") }
            PrintedTaxIds.Kind.UNRECOGNISED -> false
        }
    }

    fun isOwn(
        taxNumber: String?,
        euVatNumber: String?,
    ): Boolean = isOwn(taxNumber) || isOwn(euVatNumber)
}

/**
 * The owner's numbers as they are now: the tax number from NAV_TAX_NUMBER or the Settings page (read on
 * every call, so an entry there needs no restart), the EU VAT number from OWN_EU_VAT_NUMBER.
 */
@Component
class OwnerNumbers(
    private val taxNumber: () -> String?,
    val euVatNumber: String?,
) {
    @Autowired
    constructor(ownTaxNumber: OwnTaxNumber, props: AppProperties) : this(ownTaxNumber::get, props.ownEuVatNumber.ifBlank { null })

    /** The owner's adószám; null while it is set neither on the server nor in Settings. */
    fun taxNumber(): String? = taxNumber.invoke()?.takeIf { it.isNotBlank() }

    fun current(): OwnNumbers = OwnNumbers(taxNumber().orEmpty(), euVatNumber)
}
