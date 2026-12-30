package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.partner.api.PartnerError
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.partner.DecisionField
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal

/** The stored text of each decision field: what it may hold, checked where a value enters. */
object DecisionValues {
    /**
     * [value] in its stored form, or a 400: an enum name of the field's type, a treatment of the
     * field's direction, a deductible share between 0 and 1, `true` or `false` (only `true` for
     * [DecisionField.DUE_ON_ISSUE]).
     */
    fun normalised(
        field: DecisionField,
        value: String,
    ): String {
        val text = value.trim()
        return when (field) {
            DecisionField.VAT_TREATMENT_INBOUND -> treatment(field, text, inbound = true)

            DecisionField.VAT_TREATMENT_OUTBOUND -> treatment(field, text, inbound = false)

            DecisionField.SUPPLY_KIND -> enumName<SupplyKind>(field, text)

            DecisionField.BANK_CATEGORY -> enumName<BankCategory>(field, text)

            DecisionField.DEDUCTIBLE_SHARE -> share(field, text)

            DecisionField.REVENUE_IN_FULL -> text.lowercase().takeIf { it == "true" || it == "false" } ?: invalid(field, text)

            // The owner states it or does not: "not due on issue" is no decision, so it is cleared, never stored as false.
            DecisionField.DUE_ON_ISSUE -> text.lowercase().takeIf { it == "true" } ?: invalid(field, text)
        }
    }

    private fun treatment(
        field: DecisionField,
        text: String,
        inbound: Boolean,
    ): String {
        val treatment = VatTreatment.entries.firstOrNull { it.name == text } ?: invalid(field, text)
        if (if (inbound) !treatment.inbound else !treatment.outbound) {
            throw PartnerError.TREATMENT_DIRECTION.exception("field" to field.name, "value" to text)
        }
        return treatment.name
    }

    private inline fun <reified E : Enum<E>> enumName(
        field: DecisionField,
        text: String,
    ): String = enumValues<E>().firstOrNull { it.name == text }?.name ?: invalid(field, text)

    private fun share(
        field: DecisionField,
        text: String,
    ): String {
        val share = text.toBigDecimalOrNull() ?: invalid(field, text)
        if (share < BigDecimal.ZERO || share > BigDecimal.ONE) invalid(field, text)
        return share.stripTrailingZeros().toPlainString()
    }

    private fun invalid(
        field: DecisionField,
        text: String,
    ): Nothing = throw PartnerError.DECISION_INVALID.exception("field" to field.name, "value" to text)
}
