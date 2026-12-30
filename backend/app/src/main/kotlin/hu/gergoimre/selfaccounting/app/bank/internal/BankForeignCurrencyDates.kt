package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.fx.api.ForeignCurrencyDates
import org.springframework.stereotype.Component
import java.time.LocalDate

/** The bank rows' foreign-currency booking days, for the MNB rates the fx module fetches. */
@Component
class BankForeignCurrencyDates(
    private val transactions: BankTransactionRepository,
) : ForeignCurrencyDates {
    override fun foreignCurrencyDates(): Set<Pair<String, LocalDate>> = transactions.foreignCurrencyDates()
}
