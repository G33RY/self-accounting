package hu.gergoimre.selfaccounting.app.dashboard.internal

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.calendar.api.ObligationService
import hu.gergoimre.selfaccounting.app.calendar.api.TrackedObligation
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparisons
import hu.gergoimre.selfaccounting.app.filing.api.ShadowPhaseSummary
import hu.gergoimre.selfaccounting.app.inbox.api.Alert
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Question
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionStatus
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.calendar.Obligation
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A core calendar obligation, whether it is done (and why), and the filing that fulfils it. */
data class UpcomingObligation(
    val obligation: Obligation,
    val key: String,
    val done: Boolean,
    val doneReason: Text?,
    val filingId: FilingId?,
    val filingState: FilingState?,
    val payableHuf: Money?,
) {
    companion object {
        /**
         * The A60 is filed with its VAT return and links that filing, but is a data return that pays
         * nothing: only an obligation with a payment shows the filing's payable amount.
         */
        fun of(t: TrackedObligation) =
            UpcomingObligation(
                t.obligation,
                t.key,
                t.done,
                t.doneReason,
                t.filing?.id,
                t.filing?.state,
                t.filing?.payableHuf?.takeIf { t.obligation.payments.isNotEmpty() },
            )
    }
}

data class YearFigures(
    val year: Int,
    val revenueYearToDate: Money,
    val revenueCap: Money,
    val revenueLeftTaxFree: Money,
    val provisionalInputs: List<String>,
    val issues: List<Issue>,
    @field:Schema(
        description =
            "This year's bank credits waiting for the owner's answer (\"Is it revenue?\"); " +
                "not in revenueYearToDate until answered",
    )
    val awaitingAnswer: CreditsAwaitingAnswer,
)

/** Bank credits nothing counts until the owner answers about them: how many, and how much in each currency, as booked. */
data class CreditsAwaitingAnswer(
    val count: Int,
    val amounts: List<Money>,
) {
    companion object {
        fun of(credits: List<Money>) =
            CreditsAwaitingAnswer(
                credits.size,
                credits.groupBy { it.currency }.map { (_, list) -> list.reduce(Money::plus) }.sortedBy { it.currency.code },
            )
    }
}

/**
 * Money to keep aside, the same figure the reserve alert gives: returns not paid yet, plus estimates
 * for the periods still running (this quarter's contributions and SZJA advance, the open VAT period
 * so far, the HIPA accrued this year less the advance paid). Estimates are shown even when blocked,
 * with their issues, because the owner needs the order of magnitude.
 */
data class Reserve(
    val unpaidFilingsHuf: Money,
    val currentQuarterContributionsHuf: Money,
    val currentVatPeriodHuf: Money,
    val localBusinessTaxHuf: Money,
    @field:Schema(description = "How the HIPA part is worked out (the banded base, its days and rate); null while it cannot be computed")
    val localBusinessTaxBasis: Text?,
    val totalHuf: Money,
    val estimateIssues: List<Issue>,
)

@Schema(description = "A sales invoice with a paid date that no bank credit covers: was it paid in cash? Its page asks and records it.")
data class PaidWithoutBankCredit(
    val invoiceId: UUID,
    @field:Schema(description = "The invoice number; null when it has none") val number: String?,
    @field:Schema(description = "The invoice's question, in the request's language") val message: String,
)

data class Dashboard(
    val today: LocalDate,
    val profileMissing: Boolean,
    val upcoming: List<UpcomingObligation>,
    val openQuestions: List<Question>,
    val alerts: List<Alert>,
    /** Invoices waiting for the owner, each counted once: read by AI and unconfirmed, or needing review. */
    val invoicesToCheck: Int,
    /** How many of [invoicesToCheck] only Claude has read: not confirmed by the owner, not covered by NAV. */
    val invoicesToCheckAiRead: Int,
    val bankTransactionsNeedingReview: Int,
    @field:Schema(description = "Sales invoices marked paid that no bank credit covers, each asking whether it was paid in cash")
    val paidWithoutBankCredit: List<PaidWithoutBankCredit>,
    val year: YearFigures?,
    val reserve: Reserve?,
    @field:Schema(description = "The shadow phase while it is current (until the first return the app files is due); null otherwise.")
    val shadowPhase: ShadowPhaseSummary?,
)

@Service
class DashboardService(
    private val profiles: ProfileService,
    private val obligations: ObligationService,
    private val questions: QuestionService,
    private val alerts: AlertService,
    private val invoices: DashboardInvoices,
    private val bank: BankTransactionService,
    private val estimates: DashboardEstimates,
    private val shadow: ShadowComparisons,
    private val clock: Clock,
) {
    fun dashboard(): Dashboard {
        val today = LocalDate.now(clock)
        val profile = profiles.current()?.profile
        val upcoming =
            profile
                ?.let {
                    obligations
                        .between(it, today.minusDays(UPCOMING_PAST_DAYS), today.plusDays(UPCOMING_AHEAD_DAYS))
                        .obligations
                        .map(UpcomingObligation::of)
                }.orEmpty()
        val estimated = profile?.let { estimates.on(it, today) }
        return Dashboard(
            today = today,
            profileMissing = profile == null,
            upcoming = upcoming,
            openQuestions = questions.list(QuestionStatus.OPEN),
            alerts = alerts.list(includeAcked = false),
            invoicesToCheck = invoices.countToCheck(),
            invoicesToCheckAiRead = invoices.countAiRead(),
            bankTransactionsNeedingReview = bank.countNeedingReview(),
            paidWithoutBankCredit = invoices.paidWithoutBankCredit(),
            year = estimated?.year,
            shadowPhase = shadow.summary(),
            reserve = estimated?.reserve,
        )
    }

    /** Obligations due in [from]..[to]; by default from a month ago to [DEFAULT_MONTHS_AHEAD] months ahead. */
    fun obligations(
        from: LocalDate?,
        to: LocalDate?,
    ): List<UpcomingObligation> {
        val profile = profiles.current()?.profile ?: return emptyList()
        val today = LocalDate.now(clock)
        return obligations
            .between(profile, from ?: today.minusMonths(1), to ?: today.plusMonths(DEFAULT_MONTHS_AHEAD))
            .obligations
            .map(UpcomingObligation::of)
    }

    private companion object {
        /** The dashboard lists the obligations due from a week ago to two months ahead. */
        const val UPCOMING_PAST_DAYS = 7L
        const val UPCOMING_AHEAD_DAYS = 60L
        const val DEFAULT_MONTHS_AHEAD = 6L
    }
}
