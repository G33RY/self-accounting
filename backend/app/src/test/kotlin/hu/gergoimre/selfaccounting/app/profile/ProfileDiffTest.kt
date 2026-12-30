package hu.gergoimre.selfaccounting.app.profile

import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.profile.Activity
import hu.gergoimre.selfaccounting.core.profile.IncomeTaxRegime
import hu.gergoimre.selfaccounting.core.profile.InsuranceStatus
import hu.gergoimre.selfaccounting.core.profile.Municipality
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ProfileDiffTest {
    private val start = LocalDate.parse("2026-06-01")
    private val today = LocalDate.parse("2026-12-27")

    private fun <T> always(value: T) = listOf(Period(DateRange(start, null), value))

    private fun profile(
        insurance: List<Period<InsuranceStatus>> = always(InsuranceStatus.SECONDARY_JOB),
        costRatio: String = "0.45",
    ) = TaxpayerProfile(
        businessStart = start,
        businessEnd = null,
        insurance = insurance,
        vatStatus = always(VatStatus.STANDARD),
        vatFrequency = always(VatFilingFrequency.MONTHLY),
        incomeTaxRegime = always(IncomeTaxRegime.ATALANY),
        activities = always(listOf(Activity("6201", bd(costRatio), true))),
        localBusinessTax = always(Municipality("Budapest", "13578", bd("0.02"))),
        hasEuVatNumber = always(true),
    )

    @Test
    fun `an identical profile, even with a differently scaled cost ratio, has no difference`() {
        ProfileService.firstDifference(profile(), profile(costRatio = "0.450"), today) shouldBe null
    }

    @Test
    fun `a status change reaching back is found on its first day`() {
        val changed =
            listOf(
                Period(DateRange(start, LocalDate.parse("2026-08-31")), InsuranceStatus.SECONDARY_JOB),
                Period(DateRange(LocalDate.parse("2026-09-01"), null), InsuranceStatus.MAIN_JOB),
            )

        ProfileService.firstDifference(profile(), profile(insurance = changed), today) shouldBe LocalDate.parse("2026-09-01")
    }

    @Test
    fun `a change only in the future is not before today`() {
        val future =
            listOf(
                Period(DateRange(start, LocalDate.parse("2027-01-31")), InsuranceStatus.SECONDARY_JOB),
                Period(DateRange(LocalDate.parse("2027-02-01"), null), InsuranceStatus.MAIN_JOB),
            )

        ProfileService.firstDifference(profile(), profile(insurance = future), today) shouldBe null
    }
}
