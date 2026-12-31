package hu.gergoimre.selfaccounting.core.vat

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.time.DateRange
import java.time.LocalDate
import java.time.YearMonth

/**
 * The adjustment of input VAT deducted on a capital asset (tárgyi eszköz) or property right whose use
 * changes within its adjustment period (Áfa tv. 135–136. §), as the owner gave it: the app never
 * computes it. It is a payable item with its base on row 35 (2665 kitöltési útmutató, 35. sor).
 */
data class CapitalAssetAdjustment(
    val base: Money,
    val tax: Money,
)

/** Leaving the VAT scheme for the small business exemption (alanyi adómentesség, Áfa tv. XIII. fejezet). */
object VatSchemeExits {
    /** The first day of each exemption that follows a day under the VAT scheme, in date order. */
    fun of(profile: TaxpayerProfile): List<LocalDate> =
        profile.vatStatus
            .filter { it.value == VatStatus.SMALL_BUSINESS_EXEMPT }
            .map { it.range.start }
            .filter { profile.vatStatusOn(it.minusDays(1)) == VatStatus.STANDARD }
            .sorted()

    /**
     * The exits whose last day under the VAT scheme falls in [period]: that period's return is the one
     * that waits for the owner's row 35 answer.
     */
    fun closingIn(
        profile: TaxpayerProfile,
        period: DateRange,
    ): List<LocalDate> = of(profile).filter { period.contains(it.minusDays(1)) }
}

/**
 * What kind of asset the owner recorded, and for how many months from the month it was first put to its
 * intended use ("rendeltetésszerű használatbavétel") a change in its use can still adjust the VAT deducted on it
 * (Áfa tv. 135. §). PROPERTY's 240 months and their start are NAV's (Adózási kérdés 2023/8, nav.gov.hu); ASSET's
 * 60 months rest on secondary sources only: no official text of 135. § could be read yet.
 */
enum class CapitalAssetKind(
    val adjustmentMonths: Long,
) {
    ASSET(60),
    PROPERTY(240),
    ;

    /** The last month of the adjustment period of an asset first used in [inUseFrom]. */
    fun lastAdjustmentMonth(inUseFrom: YearMonth): YearMonth = inUseFrom.plusMonths(adjustmentMonths - 1)

    /** Whether [month] is still inside the adjustment period of an asset first used in [inUseFrom]. */
    fun inAdjustmentPeriod(
        inUseFrom: YearMonth,
        month: YearMonth,
    ): Boolean = month <= lastAdjustmentMonth(inUseFrom)
}
