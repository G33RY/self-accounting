package hu.gergoimre.selfaccounting.app.platform.i18n

import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.time.Quarter

/**
 * Params of texts stored before 2026-12-30 (alerts, bank rows' reasons, payment matches) in forms the
 * catalogs no longer use, read in today's form when the text is rendered; nothing stored is rewritten.
 * A plain `{taxType}` held the tax's code ("VAT"), now its name (`taxType.<code>`); a quarter was
 * written "2026 Q4", now as its period, which the screens write as "Q4 2026" / "2026. IV. negyedév".
 */
internal object StoredParams {
    private const val TAX_TYPE = "taxType"
    private const val QUARTER = "quarter"
    private val OLD_QUARTER = Regex("""(\d{4}) Q([1-4])""")
    private val TAX_CODES = TaxType.entries.map { it.name }.toSet()

    fun upgraded(
        template: String,
        params: Map<String, String>,
    ): Map<String, String> {
        var current = params
        val tax = params[TAX_TYPE]
        if (tax in TAX_CODES && "{$TAX_TYPE}" in template && "$TAX_TYPE.key" !in params) {
            current = current + ("$TAX_TYPE.key" to "$TAX_TYPE.$tax")
        }
        params[QUARTER]?.let(OLD_QUARTER::matchEntire)?.let { m ->
            val quarter = Quarter(m.groupValues[1].toInt(), m.groupValues[2].toInt())
            current = current + (QUARTER to "${quarter.firstDay}..${quarter.lastDay}")
        }
        return current
    }
}
