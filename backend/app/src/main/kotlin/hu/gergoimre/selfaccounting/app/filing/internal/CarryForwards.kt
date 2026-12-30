package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.AccountantFiguresRepository
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate

/**
 * Row 86 of the previous VAT period's current version, in thousand forints: a VAT period's row 82.
 * For the first period the app files, the previous return is the accountant's: its row 86 is what
 * the owner entered.
 */
@Component
class CarryForwards(
    private val repo: FilingRepository,
    private val managedFrom: ManagedFrom,
    private val accountantFigures: AccountantFiguresRepository,
) {
    fun into(
        profile: TaxpayerProfile,
        period: FilingPeriod,
    ): Result<BigDecimal> {
        val previousEnd = period.start.minusDays(1)
        return when {
            previousEnd.isBefore(profile.businessStart) -> Result.success(BigDecimal.ZERO)
            managedFrom.isExternal(period.end) == false && managedFrom.isExternal(previousEnd) == true -> opening(previousEnd)
            else -> fromPrevious(previousEnd)
        }
    }

    private fun opening(previousEnd: LocalDate): Result<BigDecimal> =
        managedFrom.openingVatCarryForward()?.let { Result.success(it) }
            ?: Result.failure(CarryForwardUnknown("external", "previousEnd" to previousEnd))

    private fun fromPrevious(previousEnd: LocalDate): Result<BigDecimal> {
        val previous =
            repo.list(FilingKind.VAT_RETURN, includeSuperseded = false).firstOrNull { it.periodEnd == previousEnd }
                ?: return Result.failure(CarryForwardUnknown("noPrevious", "previousEnd" to previousEnd))
        // In the shadow phase each period is compared on its own: the accountant's row 86, once recorded, is the next shadow's row 82.
        if (previous.state == FilingState.EXTERNAL) accountantRow86(previous)?.let { return Result.success(it) }
        if (previous.state == FilingState.BLOCKED) {
            return Result.failure(CarryForwardUnknown("previousBlocked", "previousStart" to previous.periodStart))
        }
        return (previous.result["vat"] as? Map<*, *>)
            ?.get("carryForward")
            ?.toString()
            ?.toBigDecimalOrNull()
            ?.let { Result.success(it) }
            ?: Result.failure(CarryForwardUnknown("noRow86"))
    }

    private fun accountantRow86(previous: Filing): BigDecimal? =
        accountantFigures.find(FilingKind.VAT_RETURN, previous.periodStart)?.figures?.get("86.tax")
}
