package hu.gergoimre.selfaccounting.core.rules

import java.time.LocalDate

/** The base rates MNB's service gave on [checkedOn], each from the day it takes effect. */
data class FetchedBaseRates(
    val segments: List<BaseRateSegment>,
    val checkedOn: LocalDate,
)

/** What [extendedBy] made of a fetch: the longer history, or why the fetch cannot be used. */
sealed interface BaseRateMerge {
    data class Extended(
        val rates: BaseRates,
    ) : BaseRateMerge

    /** The history stays as it was; [day] is the first day the fetch leaves unknown or contradicts. */
    data class Rejected(
        val problem: Problem,
        val day: LocalDate,
    ) : BaseRateMerge

    enum class Problem {
        /** The fetch does not say which rate was in force right after the confirmed history ends. */
        GAP,

        /** The fetch gives another rate than the confirmed history for a day both cover. */
        CONTRADICTS_CONFIRMED,
    }
}

/**
 * This confirmed history extended by [fetched]: the confirmed rates stay the floor, the fetched ones
 * after its last known day are added, and the history becomes known up to the day the fetch was
 * checked, because the rate changes only on an MNB decision. A fetch must agree with every confirmed
 * day it covers and reach back to the last confirmed day; otherwise nothing is guessed and the
 * history stays as it was.
 */
fun BaseRates.extendedBy(fetched: FetchedBaseRates): BaseRateMerge {
    val fetchedRates = BaseRates(fetched.segments, LocalDate.MAX)
    val start = fetched.segments.minOfOrNull { it.from }
    if (start == null || start.isAfter(knownUntil)) return BaseRateMerge.Rejected(BaseRateMerge.Problem.GAP, knownUntil.plusDays(1))
    // Both histories are step functions, so they agree on every shared day once they agree where either changes.
    val changes = (segments + fetched.segments).map { it.from }.filter { !it.isBefore(start) && !it.isAfter(knownUntil) } + start
    val contradiction =
        changes.sorted().firstOrNull { day ->
            val confirmed = on(day) ?: return@firstOrNull false
            fetchedRates.on(day)?.compareTo(confirmed) != 0
        }
    if (contradiction != null) return BaseRateMerge.Rejected(BaseRateMerge.Problem.CONTRADICTS_CONFIRMED, contradiction)
    return BaseRateMerge.Extended(
        BaseRates(segments + fetched.segments.filter { it.from.isAfter(knownUntil) }, maxOf(knownUntil, fetched.checkedOn)),
    )
}
