package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.filing.events.FilingFiguresChange
import hu.gergoimre.selfaccounting.app.filing.internal.FilingFigures
import hu.gergoimre.selfaccounting.app.filing.internal.FilingJobs
import hu.gergoimre.selfaccounting.app.filing.internal.HipaAdvanceRepository
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal

/** The HIPA advance the owner recorded for one year (Htv. 39/A. § (9)). */
data class HipaAdvance(
    val year: Int,
    @field:Schema(description = "In HUF; null while none is recorded for the year")
    val amountHuf: Money?,
    @field:Schema(description = "The ETag: how many times the year's advance was written, 0 while none is recorded")
    val version: Int,
) {
    companion object {
        /** The version of a year with no advance recorded: its first write makes it 1. */
        const val NONE_RECORDED = 0
    }
}

/** The HIPA advance the owner paid per year (Htv. 39/A. § (9)), in forints, as the owner recorded it. */
@Component
class HipaAdvances(
    private val repository: HipaAdvanceRepository,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val figures: FilingFigures,
    private val requests: JobRequests,
) {
    fun paid(year: Int): BigDecimal? = repository.find(year)?.amountHuf?.amount

    fun get(year: Int): HipaAdvance = repository.find(year) ?: HipaAdvance(year, null, HipaAdvance.NONE_RECORDED)

    /** Records [amountHuf] for [year] unless the year is no longer at [expectedVersion]; false then. */
    fun record(
        year: Int,
        amountHuf: BigDecimal,
        expectedVersion: Int,
    ): Boolean = repository.record(year, amountHuf, expectedVersion)

    /** Records the HIPA advance the owner paid for [year], only while it is at the version the page showed. */
    fun setPaid(
        year: Int,
        amount: BigDecimal,
        actor: String,
        ifMatch: IfMatch,
    ): HipaAdvance =
        checkNotNull(
            tx.execute {
                val previous = get(year)
                ifMatch.check(previous.version)
                if (amount.signum() < 0) throw FilingError.AMOUNT_NEGATIVE.exception()
                if (!record(year, amount, previous.version)) IfMatch.lostRace(previous.version)
                audit.record(
                    actor,
                    AuditAction.HIPA_ADVANCE_PAID_SET,
                    "hipa",
                    null,
                    mapOf("year" to year, "amountHuf" to amount, "previous" to previous.amountHuf?.amount),
                )
                figures.changed(FilingFiguresChange.HIPA_ADVANCE)
                // The year's stored HIPA return was computed without it: recompute now, not at the daily refresh.
                requests.request(FilingJobs.FILINGS_REFRESH, Catalog.text("filing.cause.hipaAdvance", "year" to year))
                get(year)
            },
        ) { "the transaction returned nothing" }
}
