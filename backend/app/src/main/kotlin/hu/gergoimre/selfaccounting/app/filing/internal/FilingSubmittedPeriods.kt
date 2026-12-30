package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.profile.api.SubmittedFilings
import hu.gergoimre.selfaccounting.app.profile.api.SubmittedPeriod
import org.springframework.stereotype.Component
import java.time.LocalDate

/** The submitted and accepted filings a retroactive profile change may affect. */
@Component
class FilingSubmittedPeriods(
    private val filings: FilingRepository,
) : SubmittedFilings {
    override fun submittedPeriodsEndingFrom(from: LocalDate): List<SubmittedPeriod> = filings.submittedPeriodsEndingFrom(from)
}
