package hu.gergoimre.selfaccounting.core.vat

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.time.DateRange
import java.time.LocalDate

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
