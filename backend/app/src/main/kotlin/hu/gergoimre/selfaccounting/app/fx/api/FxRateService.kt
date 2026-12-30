package hu.gergoimre.selfaccounting.app.fx.api

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.app.fx.events.MnbRatesStored
import hu.gergoimre.selfaccounting.app.fx.internal.FxRateRepository
import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.fx.internal.MnbException
import hu.gergoimre.selfaccounting.app.fx.internal.MnbFetchStateRepository
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.MnbRateSeries
import hu.gergoimre.selfaccounting.core.fx.RateLookup
import hu.gergoimre.selfaccounting.core.fx.VatFxElection
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

data class FxRate(
    val currency: String,
    val date: LocalDate,
    val rate: BigDecimal,
    val unit: Int,
    val source: String,
)

data class FxFetchResult(
    val from: LocalDate,
    val to: LocalDate,
    val rates: Int,
)

/** What [FxRateService.fillMissing] did: the rates it lacked, how many it stored, and MNB's failure if any. */
data class FxFillResult(
    val missing: Int,
    val stored: Int,
    val error: String? = null,
)

/** MNB official rates, stored per day; fetching is an idempotent upsert, so overlapping windows are fine. */
@Service
class FxRateService(
    private val rates: FxRateRepository,
    private val convertedItems: List<ForeignCurrencyDates>,
    private val mnb: MnbClient,
    private val props: AppProperties,
    private val state: MnbFetchStateRepository,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** When each missing (currency, date) was last asked of MNB. */
    private val attempted = ConcurrentHashMap<Pair<String, LocalDate>, Instant>()

    companion object {
        /** How often a rate MNB did not give is asked for again. */
        val RETRY_AFTER: Duration = Duration.ofHours(1)

        /** The on-demand fetch reaches back at most this many months (one MNB request each). */
        const val MAX_MONTHS = 24L

        /** How many days back the daily job fetches ([fetchRecent]). */
        const val RECENT_DAYS = 7L

        /** The longest range one backfill fetches. */
        const val MAX_BACKFILL_YEARS = 10L
    }

    /** The daily job: the last week, so a missed day or a late publication is filled in. */
    fun fetchRecent(): FxFetchResult {
        val today = LocalDate.now(clock)
        return fetch(today.minusDays(RECENT_DAYS), today)
    }

    /**
     * Fetches from MNB, right away, the rates stored items need but the table lacks: foreign-currency
     * invoices (issue and delivery date, line tax points) and bank rows (booking date), each needing a
     * rate in force on its date (core's look-back of [MnbRateSeries.MAX_DAYS_BACK] days). One
     * backfill over the missing range, at most [MAX_MONTHS] monthly requests, each under the MNB
     * client's timeout. A date is asked about at most once per [RETRY_AFTER], so a rate MNB does not
     * publish (a future date, a currency it does not quote) does not call MNB on every computation.
     * A failure is logged and returned: the converter then reports the missing rate as before.
     */
    fun fillMissing(): FxFillResult {
        val today = LocalDate.now(clock)
        val now = Instant.now(clock)
        val missing = missing().filter { key -> attempted[key]?.let { Duration.between(it, now) >= RETRY_AFTER } ?: true }
        if (missing.isEmpty()) return FxFillResult(0, 0)
        missing.forEach { attempted[it] = now }
        val from = maxOf(missing.minOf { it.second }.minusDays(MnbRateSeries.MAX_DAYS_BACK), today.minusMonths(MAX_MONTHS))
        val to = missing.maxOf { it.second }
        val currencies = missing.map { it.first }.distinct().sorted()
        var stored = 0
        return try {
            var start = from
            while (!start.isAfter(to)) {
                val end = minOf(start.plusMonths(1).minusDays(1), to)
                stored += fetch(start, end, currencies).rates
                start = end.plusDays(1)
            }
            log.info("Fetched {} MNB rates for {} missing (currency, date) pairs, {} – {}", stored, missing.size, from, to)
            FxFillResult(missing.size, stored)
        } catch (e: MnbException) {
            log.warn("MNB rates for {} – {} could not be fetched: {}", from, to, e.message)
            FxFillResult(missing.size, stored, e.message)
        }
    }

    /** Whether a stored item needs a rate the table lacks. */
    fun hasMissing(): Boolean = missing().isNotEmpty()

    private fun missing(): List<Pair<String, LocalDate>> {
        val today = LocalDate.now(clock)
        val series = mnbSeries()
        return neededRates().filter { (currency, date) ->
            // A code MNB cannot publish stays missing, as before; the invoice itself blocks on it.
            val code = CurrencyCode.ofOrNull(currency) ?: return@filter !date.isAfter(today)
            !date.isAfter(today) && series.rateInForce(code, date) is RateLookup.Missing
        }
    }

    /** The (currency, date) pairs the stored invoices and bank rows are converted at. */
    private fun neededRates(): Set<Pair<String, LocalDate>> = convertedItems.flatMapTo(mutableSetOf()) { it.foreignCurrencyDates() }

    fun backfill(
        from: LocalDate,
        to: LocalDate,
    ): FxFetchResult {
        if (to.isBefore(from)) throw FxError.TO_BEFORE_FROM.exception("from" to from, "to" to to)
        if (from.isBefore(to.minusYears(MAX_BACKFILL_YEARS))) throw FxError.RANGE_TOO_LONG.exception()
        var total = 0
        var start = from
        // One request per month keeps every MNB answer small.
        while (!start.isAfter(to)) {
            val end = minOf(start.plusMonths(1).minusDays(1), to)
            total += fetch(start, end).rates
            start = end.plusDays(1)
        }
        return FxFetchResult(from, to, total)
    }

    fun list(
        currency: String?,
        from: LocalDate,
        to: LocalDate,
    ): List<FxRate> = rates.list(currency?.uppercase(), from, to)

    /** Every stored MNB rate as core's series; the converter picks the rate in force on a date. */
    fun mnbSeries(): MnbRateSeries = MnbRateSeries(rates.mnbRates())

    /**
     * The converter for VAT bases: the taxpayer converts at the MNB rate (Áfa tv. 80. § (2) b)); core
     * supports no other election. The returns and the invoices' stored forint amounts both use it.
     */
    fun vatConverter(): FxConverter = FxConverter(mnbSeries(), VatFxElection.MNB)

    private fun fetch(
        from: LocalDate,
        to: LocalDate,
        currencies: List<String> = props.mnb.currencies,
    ): FxFetchResult {
        val fetched = mnb.getExchangeRates(from, to, currencies)
        tx.executeWithoutResult {
            rates.upsertMnb(fetched)
            state.setLastFetchAt(clock.instant())
            if (fetched.isNotEmpty()) events.publish { stamp -> MnbRatesStored(from, to, stamp.eventId, stamp.occurredAt) }
        }
        return FxFetchResult(from, to, fetched.size)
    }
}
