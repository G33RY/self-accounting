package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.rules.Sourced
import java.text.Normalizer
import java.util.Locale

/**
 * Normalises a partner or bank counterparty name so the same company matches however it is written:
 * "NORTH 7 TRADING KFT.", "North 7 Trading Kft" and "north-7-trading" all become "NORTH 7 TRADING". Accents are
 * folded (Á → A, ő → o), punctuation becomes a space and trailing legal-form words are dropped.
 */
object NameKey {
    private val LEGAL_FORMS =
        setOf(
            "KFT",
            "BT",
            "ZRT",
            "NYRT",
            "KKT",
            "EV",
            "KHT",
            "NONPROFIT",
            "LTD",
            "LIMITED",
            "PLC",
            "LLC",
            "INC",
            "PBC",
            "CORP",
            "CORPORATION",
            "CO",
            "COMPANY",
            "GMBH",
            "AG",
            "KG",
            "SARL",
            "SAS",
            "SA",
            "SRL",
            "SPA",
            "BV",
            "NV",
            "SRO",
            "SPZOO",
            "OY",
            "AB",
            "AS",
            "APS",
            "OU",
        )
    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NON_ALPHANUMERIC = Regex("[^A-Z0-9]+")

    fun of(name: String): String {
        val folded = COMBINING_MARKS.replace(Normalizer.normalize(name, Normalizer.Form.NFD), "")
        val tokens =
            NON_ALPHANUMERIC
                .replace(folded.uppercase(Locale.ROOT), " ")
                .trim()
                .split(' ')
                .filter { it.isNotEmpty() }
        var end = tokens.size
        while (end > 1 && tokens[end - 1] in LEGAL_FORMS) end--
        return tokens.subList(0, end).joinToString(" ")
    }

    /** Accent-folded upper-case text, for keyword search in bank descriptions. */
    fun fold(text: String): String =
        NON_ALPHANUMERIC
            .replace(
                COMBINING_MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").uppercase(Locale.ROOT),
                " ",
            ).trim()
}

/** EU member states by ISO 3166 code; Greece's VAT prefix is EL, not GR. */
object EuMemberStates {
    // TODO(RuleBook): move next to the yearly rules if membership ever changes (e.g. an accession).
    val codes: Sourced<Set<String>> =
        Sourced.confirmed(
            setOf(
                "AT",
                "BE",
                "BG",
                "HR",
                "CY",
                "CZ",
                "DK",
                "EE",
                "FI",
                "FR",
                "DE",
                "GR",
                "HU",
                "IE",
                "IT",
                "LV",
                "LT",
                "LU",
                "MT",
                "NL",
                "PL",
                "PT",
                "RO",
                "SK",
                "SI",
                "ES",
                "SE",
            ),
            "EUSZ 52. cikk (1): 27 tagállam 2020-02-01 óta",
        )

    fun isMember(countryCode: String): Boolean = countryCode.uppercase(Locale.ROOT) in codes.value

    /** The country of a community VAT number from its prefix (EL → GR), or null when the prefix is not a member state. */
    fun countryOfVatNumber(vatNumber: String): String? {
        val prefix = normaliseVatNumber(vatNumber).take(2)
        val country = if (prefix == "EL") "GR" else prefix
        return country.takeIf { isMember(it) }
    }

    fun normaliseVatNumber(vatNumber: String): String = vatNumber.uppercase(Locale.ROOT).filter { it.isLetterOrDigit() }
}
