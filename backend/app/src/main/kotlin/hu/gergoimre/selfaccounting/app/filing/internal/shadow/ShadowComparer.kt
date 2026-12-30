package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.filing.api.FigureDifference
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.PaymentSignal
import hu.gergoimre.selfaccounting.app.filing.api.PaymentSignalStatus
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparison
import hu.gergoimre.selfaccounting.app.filing.api.ShadowStatus
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.platform.common.Json
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** The app's shadow of each of the accountant's returns, compared with their recorded figures and the tax the bank shows paid. */
@Component
class ShadowComparer(
    private val filings: FilingRepository,
    private val figures: AccountantFiguresRepository,
    private val payments: ShadowPayments,
    private val json: Json,
) {
    /** The accountant's returns in the shadow window: required EXTERNAL filings from [shadowFrom] to the day before [from]. */
    fun window(
        shadowFrom: LocalDate,
        from: LocalDate,
    ): List<Filing> =
        filings
            .list(null, includeSuperseded = false)
            .filter {
                it.state == FilingState.EXTERNAL && it.required &&
                    !it.periodStart.isBefore(
                        shadowFrom,
                    ) && it.periodEnd.isBefore(from)
            }.sortedWith(compareBy({ it.periodStart }, { it.kind }))

    fun compare(window: List<Filing>): List<ShadowComparison> {
        if (window.isEmpty()) return emptyList()
        val signals = payments.signals()
        return window.map { filing -> compare(filing, signals[filing.id].orEmpty()) }
    }

    private fun compare(
        filing: Filing,
        signals: List<PaymentSignal>,
    ): ShadowComparison {
        val recorded = figures.find(filing.kind, filing.periodStart)
        val unit = ReturnFigures.unit(filing.kind)
        val app =
            ReturnFigures.app(filing, json).mapValues {
                if (unit ==
                    FigureUnit.HUF
                ) {
                    it.value.setScale(0, RoundingMode.HALF_UP)
                } else {
                    it.value
                }
            }
        val required = ReturnFigures.required(filing.kind, app)
        val comparison =
            ShadowComparison(
                filing.id,
                filing.kind,
                filing.periodStart,
                filing.periodEnd,
                filing.deadline,
                ShadowStatus.CANNOT_COMPUTE,
                unit,
                app,
                required,
                emptyList(),
                emptyList(),
                signals,
                recorded,
                AccountantFigures.versionOf(recorded),
            )
        if (filing.issues.any { it.blocking }) return comparison
        val values = recorded?.figures.orEmpty()
        val differences = differences(app, values)
        val missing = required.filter { it !in values }
        val status =
            when {
                differences.isNotEmpty() || signals.any { it.status == PaymentSignalStatus.DIFFERENCE } -> ShadowStatus.DIFFERENCE
                recorded == null || missing.isNotEmpty() -> ShadowStatus.NOT_RECORDED
                else -> ShadowStatus.MATCH
            }
        return comparison.copy(status = status, missingFigures = missing, differences = differences)
    }

    /** The accountant's recorded figures that differ from the app's (a figure the app does not have counts as zero). */
    private fun differences(
        app: Map<String, BigDecimal>,
        recorded: Map<String, BigDecimal>,
    ): List<FigureDifference> =
        recorded.keys.sorted().mapNotNull { key ->
            val ours = app[key] ?: BigDecimal.ZERO
            val theirs = recorded.getValue(key)
            if (ours.compareTo(theirs) == 0) null else FigureDifference(key, ours, theirs, theirs - ours)
        }
}
