package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.platform.common.firstDayOf
import hu.gergoimre.selfaccounting.app.platform.common.lastDayOf
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.reserve.TaxReserve
import hu.gergoimre.selfaccounting.core.reserve.TaxReserves
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.YearMonth

/**
 * The money to keep aside today, worked out once for the Overview's "To set aside" and the reserve
 * alert, so the two never disagree: core's [TaxReserves] on the returns not paid yet, the open VAT
 * period's invoices so far, the year's revenue and the HIPA advance paid.
 */
@Service
class TaxReserveService(
    private val filings: FilingService,
    private val inputs: FilingInputs,
    private val vat: VatEngine,
    private val hipaAdvances: HipaAdvances,
    private val ruleBook: RuleBook,
) {
    private val reserves = TaxReserves(ruleBook)

    /** [reserve], and the issues of the VAT estimate (an invoice that could not be counted). */
    data class Estimate(
        val reserve: TaxReserve,
        val vatIssues: List<Issue>,
    )

    /** The reserve on [today]; null when the rule book does not have the year. */
    fun on(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): Estimate? {
        if (!ruleBook.has(today.year)) return null
        val revenue = inputs.revenue(profile, firstDayOf(today.year), today).items
        val (start, end) = openVatPeriod(profile, today)
        val vatInputs = inputs.vatLines(start, end)
        val vatResult = vat.computePeriod(profile, DateRange(start, end), vatInputs.lines)
        val reserve =
            reserves.on(
                profile,
                today,
                revenue,
                unpaidReturns = unpaidReturns(),
                vatSoFar = vatResult.payable,
                hipaAdvancePaid = hipaAdvances.paid(today.year)?.let(Forint::of) ?: Forint.ZERO,
            )
        return Estimate(reserve, vatInputs.issues + vatResult.issues)
    }

    /** Every current return computed and not paid yet, whatever its kind. */
    private fun unpaidReturns() =
        filings
            .list(null, includeSuperseded = false)
            .filter { it.state in UNPAID && it.paidAt == null }
            .mapNotNull { it.payableHuf }
            .sum(Forint.HUF)

    /**
     * The VAT period [today] falls in, by the filing frequency: no return exists for it yet, so its
     * invoices so far are estimated. Without a frequency it is the month.
     */
    private fun openVatPeriod(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): Pair<LocalDate, LocalDate> {
        val month = YearMonth.from(today)
        val quarter = Quarter.of(today)
        val (start, end) =
            when (profile.vatFrequencyOn(today)) {
                VatFilingFrequency.QUARTERLY -> quarter.firstDay to quarter.lastDay
                VatFilingFrequency.ANNUAL -> firstDayOf(today.year) to lastDayOf(today.year)
                VatFilingFrequency.MONTHLY, null -> month.atDay(1) to month.atEndOfMonth()
            }
        return maxOf(start, profile.businessStart) to end
    }

    private companion object {
        val UNPAID = setOf(FilingState.AWAITING_APPROVAL, FilingState.APPROVED, FilingState.SUBMITTED, FilingState.ACCEPTED)
    }
}
