package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.invoice.api.ImportOutcome
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSource
import hu.gergoimre.selfaccounting.app.nav.api.NavSyncStatus
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

data class NavSyncResult(
    val skipped: Text?,
    val from: LocalDate?,
    val to: LocalDate?,
    val created: Int,
    val existing: Int,
)

/**
 * Pulls OUTBOUND and INBOUND invoices from NAV Online Számla in windows of at most 35 days (the
 * query API's limit). It re-reads a few days before the last synced day, because invoices can be
 * reported to NAV days after their issue date; imports are idempotent, so overlap is harmless.
 */
@Service
class NavSyncService(
    private val source: InvoiceSource,
    private val invoices: InvoiceService,
    private val profiles: ProfileService,
    private val state: NavSyncStateRepository,
    private val clock: Clock,
) : NavSyncStatus {
    override fun connected(): Boolean = source.enabled

    override fun lastSyncAt(): Instant? = state.lastSyncAt()

    /** Why a sync cannot run now (NAV not connected, no profile); null when it can. */
    fun cannotRun(): Text? =
        when {
            !source.enabled -> Catalog.text("sync.navNotConnected")
            profiles.current() == null -> Catalog.text("sync.noProfile")
            else -> null
        }

    /** Runs as the nav-sync job, whose claim keeps two syncs apart. */
    fun sync(): NavSyncResult {
        cannotRun()?.let { return NavSyncResult(it, null, null, 0, 0) }
        val profile = checkNotNull(profiles.current()) { "cannotRun() checked the profile" }.profile
        val today = LocalDate.now(clock)
        val syncedUntil = state.syncedUntil()
        val from = maxOf(profile.businessStart, syncedUntil?.minusDays(OVERLAP_DAYS) ?: profile.businessStart)
        val outcomes = mutableListOf<ImportOutcome>()
        var start = from
        while (!start.isAfter(today)) {
            val end = minOf(start.plusDays(WINDOW_DAYS - 1), today)
            outcomes += importWindow(start, end)
            // Progress is saved per window so a failure resumes where it stopped.
            state.setSyncedUntil(end)
            start = end.plusDays(1)
        }
        val created = outcomes.count { it == ImportOutcome.CREATED }
        val existing = outcomes.count { it == ImportOutcome.EXISTING }
        state.setLastSyncAt(clock.instant())
        return NavSyncResult(null, from, today, created, existing)
    }

    private fun importWindow(
        start: LocalDate,
        end: LocalDate,
    ): List<ImportOutcome> =
        InvoiceDirection.entries.flatMap { direction ->
            source.fetch(direction, start, end).map { invoices.importFromSource(it, Actor.SYSTEM) }
        }

    companion object {
        const val WINDOW_DAYS = 35L
        const val OVERLAP_DAYS = 10L
    }
}
