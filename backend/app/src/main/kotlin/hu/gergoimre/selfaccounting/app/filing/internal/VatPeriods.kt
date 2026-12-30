package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.time.Quarter
import java.time.Month
import java.time.YearMonth

/** The VAT return periods of the months [first]..[last], by the profile's filing frequency in each month. */
internal object VatPeriods {
    fun between(
        profile: TaxpayerProfile,
        first: YearMonth,
        last: YearMonth,
    ): List<FilingPeriod> {
        val result = mutableListOf<FilingPeriod>()
        var month = first
        while (!month.isAfter(last)) {
            val end = month.atEndOfMonth()
            val active = profile.isActiveOn(month.atDay(1)) || profile.isActiveOn(end)
            if (active) {
                when (profile.vatFrequencyOn(end)) {
                    VatFilingFrequency.MONTHLY -> {
                        result += FilingPeriod(FilingKind.VAT_RETURN, month.atDay(1), end)
                    }

                    VatFilingFrequency.QUARTERLY -> {
                        grouped(profile, month, Quarter.of(month).months, VatFilingFrequency.QUARTERLY)?.let(result::add)
                    }

                    VatFilingFrequency.ANNUAL -> {
                        grouped(
                            profile,
                            month,
                            Month.entries.map { YearMonth.of(month.year, it) },
                            VatFilingFrequency.ANNUAL,
                        )?.let(result::add)
                    }

                    null -> {
                        result +=
                            FilingPeriod(
                                FilingKind.VAT_RETURN,
                                month.atDay(1),
                                end,
                                listOf(issue("VAT_FREQUENCY_MISSING", blocking = true, "month" to month)),
                            )
                    }
                }
            }
            month = month.plusMonths(1)
        }
        return result
    }

    /**
     * A quarterly or annual period is emitted at its last month when every month in it has the same
     * frequency; a month whose group is broken by a frequency change is emitted alone and blocked.
     */
    private fun grouped(
        profile: TaxpayerProfile,
        month: YearMonth,
        group: List<YearMonth>,
        frequency: VatFilingFrequency,
    ): FilingPeriod? {
        val consistent =
            group
                .filter { profile.isActiveOn(it.atEndOfMonth()) || profile.isActiveOn(it.atDay(1)) }
                .all { profile.vatFrequencyOn(it.atEndOfMonth()) == frequency }
        if (consistent) {
            return if (month ==
                group.last()
            ) {
                FilingPeriod(FilingKind.VAT_RETURN, group.first().atDay(1), group.last().atEndOfMonth())
            } else {
                null
            }
        }
        return FilingPeriod(
            FilingKind.VAT_RETURN,
            month.atDay(1),
            month.atEndOfMonth(),
            listOf(issue("VAT_FREQUENCY_CHANGED", blocking = true, "month" to month)),
        )
    }
}
