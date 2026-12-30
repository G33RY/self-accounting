package hu.gergoimre.selfaccounting.app.fx.api

import java.time.LocalDate

/**
 * A module whose stored items are converted to forints at MNB rates: the (currency code, date)
 * pairs they are converted at, so the fx module can fetch the rates it lacks. The codes are as
 * stored, trimmed and upper-case; HUF is never listed.
 */
interface ForeignCurrencyDates {
    fun foreignCurrencyDates(): Set<Pair<String, LocalDate>>
}
