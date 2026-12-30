package hu.gergoimre.selfaccounting.core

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
import java.time.LocalDate

object Fixtures {
    val BUDAPEST = Municipality("Budapest", "13578", bd("0.02"))
    val IT_SERVICES = Activity("6201", bd("0.45"), needsSecondaryQualification = true)

    fun d(text: String): LocalDate = LocalDate.parse(text)

    fun <T> always(
        from: LocalDate,
        value: T,
    ) = listOf(Period(DateRange(from, null), value))

    /** A second-job, standard-VAT, átalány sole trader active from [start], Budapest, one IT activity. */
    fun profile(
        start: LocalDate = d("2026-01-01"),
        insurance: List<Period<InsuranceStatus>> = always(start, InsuranceStatus.SECONDARY_JOB),
        vatStatus: List<Period<VatStatus>> = always(start, VatStatus.STANDARD),
        activity: Activity = IT_SERVICES,
        end: LocalDate? = null,
    ) = TaxpayerProfile(
        businessStart = start,
        businessEnd = end,
        insurance = insurance,
        vatStatus = vatStatus,
        vatFrequency = always(start, VatFilingFrequency.MONTHLY),
        incomeTaxRegime = always(start, IncomeTaxRegime.ATALANY),
        activities = always(start, listOf(activity)),
        localBusinessTax = always(start, BUDAPEST),
        hasEuVatNumber = always(start, true),
    )
}
