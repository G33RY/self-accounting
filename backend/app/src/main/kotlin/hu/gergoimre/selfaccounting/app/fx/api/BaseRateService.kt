package hu.gergoimre.selfaccounting.app.fx.api

import hu.gergoimre.selfaccounting.app.fx.internal.BaseRateRepository
import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.platform.alerts.OperationalAlerts
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.rules.BaseRateMerge
import hu.gergoimre.selfaccounting.core.rules.BaseRateSegment
import hu.gergoimre.selfaccounting.core.rules.BaseRates
import hu.gergoimre.selfaccounting.core.rules.FetchedBaseRates
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.rules.SelfCheckSurchargeRule
import hu.gergoimre.selfaccounting.core.rules.extendedBy
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

/** The base rate the owner sees: the latest rate in force today, since when, and when MNB was last checked. */
data class BaseRateStatus(
    /** As a fraction: 0.055 for 5.50%. */
    val rate: BigDecimal,
    val since: LocalDate,
    /** Null until a fetch was used; the rule book's history alone is shown then. */
    val checkedAt: Instant?,
)

/** What one fetch of MNB's base rates did. */
sealed interface BaseRateFetch {
    /** The answer was stored: [current] is in force on [checkedOn], the last day now known. */
    data class Stored(
        val current: BaseRateSegment,
        val checkedOn: LocalDate,
    ) : BaseRateFetch

    /** The answer was not used, the owner was alerted, and the history stays as it was. */
    data class Rejected(
        val problem: BaseRateMerge.Problem,
        val day: LocalDate,
    ) : BaseRateFetch
}

/**
 * The central bank base rate for the self-check surcharge (Art. 212. § (1)): the rule book's confirmed
 * history, extended past its last known day by MNB's base-rate service. A fetch is used only when it
 * agrees with the confirmed history and leaves no gap; otherwise nothing is guessed, the owner is
 * alerted and self-checks after the last known day stay blocked.
 */
@Service
class BaseRateService(
    private val stored: BaseRateRepository,
    private val mnb: MnbClient,
    private val ruleBook: RuleBook,
    private val alerts: OperationalAlerts,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    /** The rule book's surcharge rule with the fetched base rates; null while the rule book has none. */
    fun selfCheckSurcharge(): SelfCheckSurchargeRule? {
        val rule = ruleBook.selfCheckSurcharge ?: return null
        val fetched = stored.fetched() ?: return rule
        return when (val merge = rule.baseRates.value.extendedBy(fetched)) {
            is BaseRateMerge.Extended -> {
                rule.copy(
                    baseRates =
                        rule.baseRates.copy(value = merge.rates, source = "${rule.baseRates.source}; $SERVICE, ${fetched.checkedOn}"),
                )
            }

            // An answer stored before the rule book changed and that no longer agrees with it: the rule book alone counts.
            is BaseRateMerge.Rejected -> {
                rule
            }
        }
    }

    fun status(): BaseRateStatus? {
        val rates = history() ?: return null
        val today = LocalDate.now(clock)
        val current = rates.segments.filter { !it.from.isAfter(today) }.maxByOrNull { it.from } ?: return null
        return BaseRateStatus(current.rate, current.from, stored.lastCheckedAt())
    }

    /**
     * Asks MNB for every rate since the confirmed history begins and stores the answer when it
     * extends that history; null while the rule book has no surcharge rule to extend. MNB's failure
     * ([hu.gergoimre.selfaccounting.app.fx.internal.MnbException]) is thrown, for the job to retry.
     */
    fun fetch(): BaseRateFetch? {
        val floor = ruleBook.selfCheckSurcharge?.baseRates?.value ?: return null
        val today = LocalDate.now(clock)
        // From a day early, so the first confirmed change is in the answer even if MNB's range excludes its start.
        val answer = FetchedBaseRates(mnb.getBaseRates(floor.segments.minOf { it.from }.minusDays(1), today), today)
        return when (val merge = floor.extendedBy(answer)) {
            is BaseRateMerge.Extended -> {
                tx.executeWithoutResult { stored.replace(answer) }
                BaseRateFetch.Stored(
                    merge.rates.segments
                        .filter { !it.from.isAfter(today) }
                        .maxBy { it.from },
                    today,
                )
            }

            is BaseRateMerge.Rejected -> {
                val knownUntil = checkNotNull(history()).knownUntil
                alerts.warn(
                    code = ALERT,
                    text = Catalog.text("alert.$ALERT.${merge.problem.name}", "day" to merge.day, "knownUntil" to knownUntil),
                    dedupeKey = "mnb-base-rate-rejected:${merge.problem}:${merge.day}",
                )
                BaseRateFetch.Rejected(merge.problem, merge.day)
            }
        }
    }

    private fun history(): BaseRates? = selfCheckSurcharge()?.baseRates?.value

    private companion object {
        const val ALERT = "MNB_BASE_RATE_REJECTED"
        const val SERVICE = "MNB alapkamat webszolgáltatás, http://www.mnb.hu/alapkamat.asmx"
    }
}
