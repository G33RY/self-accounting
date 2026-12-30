package hu.gergoimre.selfaccounting.app.dashboard.internal

import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.TaxReserveService
import hu.gergoimre.selfaccounting.app.platform.i18n.IssueAggregation
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.profile.TaxpayerProfile
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import org.springframework.stereotype.Component
import java.time.LocalDate

/** The dashboard's figures of the running year, and the money to keep aside ([TaxReserveService], as the reserve alert says). */
@Component
class DashboardEstimates(
    private val inputs: FilingInputs,
    private val atalany: AtalanyEngine,
    private val reserves: TaxReserveService,
    private val ruleBook: RuleBook,
) {
    data class Estimates(
        val year: YearFigures,
        val reserve: Reserve?,
    )

    /** The year so far and the reserve on [today]; null when the rule book does not have the year. */
    fun on(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): Estimates? {
        if (!ruleBook.has(today.year)) return null
        val revenue = inputs.revenue(profile, today.withDayOfYear(1), today)
        val result = atalany.computeYear(profile, today.year, revenue.items)
        val year =
            YearFigures(
                today.year,
                result.revenueTotal,
                result.revenueCap,
                result.revenueLeftTaxFree,
                result.provisionalInputs,
                IssueAggregation.aggregate(revenue.issues + result.issues),
                CreditsAwaitingAnswer.of(revenue.awaitingAnswer),
            )
        return Estimates(year, reserve(profile, today))
    }

    private fun reserve(
        profile: TaxpayerProfile,
        today: LocalDate,
    ): Reserve? {
        val (reserve, vatIssues) = reserves.on(profile, today) ?: return null
        return Reserve(
            unpaidFilingsHuf = reserve.unpaidReturns,
            currentQuarterContributionsHuf = reserve.contributions,
            currentVatPeriodHuf = reserve.vatSoFar,
            localBusinessTaxHuf = reserve.localBusinessTax,
            localBusinessTaxBasis = reserve.localBusinessTaxBasis,
            totalHuf = reserve.total,
            estimateIssues = IssueAggregation.aggregate(vatIssues + reserve.blockingIssues),
        )
    }
}
