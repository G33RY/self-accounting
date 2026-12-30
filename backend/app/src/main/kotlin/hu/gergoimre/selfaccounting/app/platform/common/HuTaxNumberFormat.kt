package hu.gergoimre.selfaccounting.app.platform.common

/** The Hungarian adószám, 12345678-1-42: the törzsszám, the VAT code and the county code. */
object HuTaxNumberFormat {
    /** The digits of the törzsszám, which names the taxpayer. */
    const val TORZSSZAM_DIGITS = 8

    /** The digits of the whole adószám. */
    const val DIGITS = 11

    enum class Problem { FORMAT, CHECKSUM }

    private val TAX_NUMBER = Regex("\\d{8}(-?[1-5]-?\\d{2})?")
    private val CDV_WEIGHTS = intArrayOf(9, 7, 3, 1, 9, 7, 3)
    private const val CDV_MODULUS = 10

    /**
     * An adószám (12345678-1-42) or its törzsszám (12345678): eight digits whose last is the check
     * digit of the first seven (weights 9, 7, 3, 1, 9, 7, 3; the digit makes the sum a multiple of
     * ten), then the VAT code 1–5 and the two-digit county code. Spaces are ignored. Null when it is valid.
     */
    fun check(raw: String): Problem? {
        val compact = raw.trim().replace(" ", "")
        if (!TAX_NUMBER.matches(compact)) return Problem.FORMAT
        val digits = compact.filter(Char::isDigit).map { it - '0' }
        val sum = CDV_WEIGHTS.indices.sumOf { digits[it] * CDV_WEIGHTS[it] }
        val checkDigit = digits[CDV_WEIGHTS.size]
        return if ((CDV_MODULUS - sum % CDV_MODULUS) % CDV_MODULUS == checkDigit) null else Problem.CHECKSUM
    }

    /** A whole, valid adószám written as 12345678-1-42; null when [raw] is not one (a törzsszám alone is not). */
    fun normalisedWhole(raw: String): String? {
        if (check(raw) != null) return null
        val digits = raw.filter(Char::isDigit)
        if (digits.length != DIGITS) return null
        return "${digits.take(TORZSSZAM_DIGITS)}-${digits[TORZSSZAM_DIGITS]}-${digits.takeLast(2)}"
    }
}
