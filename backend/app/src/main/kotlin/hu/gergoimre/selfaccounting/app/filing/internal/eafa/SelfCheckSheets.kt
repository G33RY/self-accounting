package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.revision.SelfCheckSurcharge
import hu.gergoimre.selfaccounting.core.rules.SelfCheckSurchargeRule
import hu.gergoimre.selfaccounting.nav.eafa.declaration.SelfCheckSheet
import java.math.RoundingMode
import java.time.LocalDate

/**
 * The 04 sheet (`selfCheckAttachment`) of a self-check filed over M2M, from the payable (row 84) and
 * carried-forward (row 86) tax of the earlier and the new version, in thousand forints.
 *
 * Only what the app can file correctly goes: no change of either row (a zero sheet), or more payable
 * tax with its surcharge computed by the rule book's [SelfCheckSurchargeRule]. Less payable tax needs
 * the owner's choice what to do with the difference (`returnDecision`), and a changed carry-forward
 * has no settled surcharge treatment here, so both are filed by hand.
 */
object SelfCheckSheets {
    data class Change(
        val oldPayable: Long,
        val newPayable: Long,
        val oldCarryForward: Long,
        val newCarryForward: Long,
        /** The earlier version was itself a self-check (`repeatedSelfCheck`). */
        val repeated: Boolean,
        /** The original return's due date. */
        val dueDate: LocalDate,
        val selfCheckDate: LocalDate,
        /** When the original return was filed in eÁFA. */
        val originalSubmitted: LocalDate?,
    )

    sealed interface Outcome {
        data class Sheet(
            val sheet: SelfCheckSheet,
        ) : Outcome

        data class Blocked(
            val issue: Issue,
        ) : Outcome
    }

    fun sheet(
        change: Change,
        rule: SelfCheckSurchargeRule?,
    ): Outcome {
        val growth = change.newPayable - change.oldPayable
        return when {
            growth < 0 || change.newCarryForward != change.oldCarryForward -> {
                Outcome.Blocked(issue("EAFA_SELF_CHECK_MANUAL", blocking = true, "from" to change.oldPayable, "to" to change.newPayable))
            }

            growth == 0L -> {
                Outcome.Sheet(SelfCheckSheet(change.repeated, null, null, 0, null))
            }

            rule == null -> {
                Outcome.Blocked(
                    issue("RULES_MISSING", blocking = true, "law" to SelfCheckSurchargeRule.LAW, variant = "selfCheckSurcharge"),
                )
            }

            else -> {
                surcharged(change, rule, growth)
            }
        }
    }

    /** The sheet of a self-check that raises the payable tax by [growth] thousand forints, with its surcharge. */
    private fun surcharged(
        change: Change,
        rule: SelfCheckSurchargeRule,
        growth: Long,
    ): Outcome {
        val input =
            SelfCheckSurcharge.Input(
                Forint.of(growth * THOUSAND),
                change.dueDate,
                change.selfCheckDate,
                change.repeated,
                refundClaim = false,
                originalSubmittedInEafa = change.originalSubmitted,
            )
        return when (val result = SelfCheckSurcharge.compute(rule, input)) {
            is SelfCheckSurcharge.Result.Due -> {
                val amount =
                    result.amount
                        .amountInUnitsOf(Forint.THOUSAND)
                        .setScale(0, RoundingMode.HALF_UP)
                        .longValueExact()
                Outcome.Sheet(SelfCheckSheet(change.repeated, growth, amount, growth, 0))
            }

            is SelfCheckSurcharge.Result.Exempt -> {
                Outcome.Sheet(SelfCheckSheet(change.repeated, growth, 0L, growth, 0))
            }

            is SelfCheckSurcharge.Result.RateUnknown -> {
                Outcome.Blocked(issue("EAFA_SURCHARGE_RATE_UNKNOWN", blocking = true, "day" to result.day))
            }
        }
    }

    private const val THOUSAND = 1_000L
}
