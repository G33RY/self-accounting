package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.exception
import java.math.BigDecimal

/** What the owner may record as the accountant's figures of a return: known keys, whole amounts in range, every needed one. */
object ShadowFigureChecks {
    /** Longest figure key quoted back in the refusal of an unknown one. */
    private const val MAX_QUOTED_KEY = 40
    private val MAX_AMOUNT = BigDecimal("1000000000000")

    /** [values] whole and sorted by key; refused when one is not allowed or one the app's figures need is missing. */
    fun validated(
        filing: Filing,
        values: Map<String, BigDecimal>,
        json: Json,
    ): Map<String, BigDecimal> {
        val kind = filing.kind
        for ((key, value) in values) {
            requireKnown(kind, key)
            requireWhole(kind, key, value)
            requireInRange(kind, key, value)
        }
        val missing = ReturnFigures.required(kind, ReturnFigures.app(filing, json)) - values.keys
        if (missing.isNotEmpty()) {
            throw FilingError.SHADOW_MISSING_FIGURES.exception("missing" to missing.joinToString(), "unit" to ReturnFigures.unit(kind))
        }
        return values.mapValues { it.value.setScale(0) }.toSortedMap()
    }

    private fun requireKnown(
        kind: FilingKind,
        key: String,
    ) {
        if (!ReturnFigures.isKnown(kind, key)) {
            throw FilingError.SHADOW_UNKNOWN_FIGURE.exception(
                "figure" to key.take(MAX_QUOTED_KEY),
                "kind" to kind,
                "keys" to ReturnFigures.describeKeys(kind),
            )
        }
    }

    private fun requireWhole(
        kind: FilingKind,
        key: String,
        value: BigDecimal,
    ) {
        if (value.stripTrailingZeros().scale() > 0) {
            throw FilingError.SHADOW_NOT_WHOLE.exception("figure" to key, "value" to value, "unit" to ReturnFigures.unit(kind))
        }
    }

    private fun requireInRange(
        kind: FilingKind,
        key: String,
        value: BigDecimal,
    ) {
        if (value.signum() < 0 && ReturnFigures.isNonNegative(kind, key)) {
            throw FilingError.SHADOW_NEGATIVE.exception("figure" to key, "value" to value)
        }
        if (value.abs() >= MAX_AMOUNT) throw FilingError.SHADOW_TOO_LARGE.exception("figure" to key, "value" to value)
    }
}
