package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.platform.common.HuTaxNumberFormat

/**
 * Format checks of tax identifiers, offline: the Hungarian adószám with its check digit, and the
 * EU VAT number's national format. Nothing is looked up (no VIES call).
 */
object IdentifierChecks {
    enum class Problem { FORMAT, CHECKSUM }

    /** A Hungarian adószám or its törzsszám, with its check digit ([HuTaxNumberFormat.check]). Null when it is valid. */
    fun huTaxNumber(raw: String): Problem? =
        when (HuTaxNumberFormat.check(raw)) {
            null -> null
            HuTaxNumberFormat.Problem.FORMAT -> Problem.FORMAT
            HuTaxNumberFormat.Problem.CHECKSUM -> Problem.CHECKSUM
        }

    /**
     * The national formats of EU VAT numbers, after the two-letter prefix (Greece uses EL, Northern
     * Ireland XI), as the European Commission's VIES documents them.
     */
    private val EU_VAT_FORMATS: Map<String, Regex> =
        mapOf(
            "AT" to "U\\d{8}",
            "BE" to "[01]\\d{9}",
            "BG" to "\\d{9,10}",
            "CY" to "\\d{8}[A-Z]",
            "CZ" to "\\d{8,10}",
            "DE" to "\\d{9}",
            "DK" to "\\d{8}",
            "EE" to "\\d{9}",
            "EL" to "\\d{9}",
            "ES" to "[A-Z0-9]\\d{7}[A-Z0-9]",
            "FI" to "\\d{8}",
            "FR" to "[A-HJ-NP-Z0-9]{2}\\d{9}",
            "HR" to "\\d{11}",
            "HU" to "\\d{8}",
            "IE" to "\\d{7}[A-W][A-I]?|\\d[A-Z+*]\\d{5}[A-W]",
            "IT" to "\\d{11}",
            "LT" to "\\d{9}|\\d{12}",
            "LU" to "\\d{8}",
            "LV" to "\\d{11}",
            "MT" to "\\d{8}",
            "NL" to "\\d{9}B\\d{2}",
            "PL" to "\\d{10}",
            "PT" to "\\d{9}",
            "RO" to "\\d{2,10}",
            "SE" to "\\d{12}",
            "SI" to "\\d{8}",
            "SK" to "\\d{10}",
            "XI" to "\\d{9}|\\d{12}|GD\\d{3}|HA\\d{3}",
        ).mapValues { Regex(it.value) }

    /** The two-letter prefixes of EU VAT numbers. */
    val EU_VAT_PREFIXES: Set<String> get() = EU_VAT_FORMATS.keys

    /** Null when [raw] is a well-formed EU VAT number (prefix and national format). */
    fun euVatNumber(raw: String): Problem? {
        val compact = raw.uppercase().filter { it.isLetterOrDigit() || it == '+' || it == '*' }
        val format = EU_VAT_FORMATS[compact.take(2)] ?: return Problem.FORMAT
        return if (format.matches(compact.drop(2))) null else Problem.FORMAT
    }
}
