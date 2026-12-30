package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.filing.api.ComputedFiling
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingChange
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.RefreshSummary
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Recomputes every finished period and stores what changed as new versions (FilingService.refreshAll):
 * an unchanged computation creates nothing, a submitted one is never overwritten but revised.
 */
@Component
class FilingRefresher(
    private val repo: FilingRepository,
    private val calculator: FilingCalculator,
    private val profiles: ProfileService,
    private val managedFrom: ManagedFrom,
    private val clock: Clock,
    private val audit: AuditLog,
    private val announcements: FilingAnnouncements,
    private val revisionChecks: RevisionChecks,
    private val carryForwards: CarryForwards,
) {
    private val lock = ReentrantLock()

    fun refreshAll(causes: List<Text>): RefreshSummary =
        lock.withLock {
            val current = profiles.current() ?: return RefreshSummary(0, 0, 0, Catalog.text("sync.noProfile"))
            val from =
                managedFrom.get() ?: run {
                    managedFrom.raiseMissing()
                    return RefreshSummary(0, 0, 0, Catalog.text("sync.managedFromMissing"))
                }
            val today = LocalDate.now(clock)
            var computed = 0
            val changes = mutableListOf<FilingChange>()

            fun take(c: ComputedFiling) {
                computed++
                val change = if (c.periodEnd.isBefore(from)) reconcileExternal(c) else reconcile(c, causes)
                change?.let(changes::add)
            }
            // One period at a time: a VAT period's row 82 is the previous period's row 86 as just reconciled.
            calculator.vatPeriods(current.profile, today).forEach {
                take(calculator.computeVat(current.profile, current.version, it, carryForwards.into(current.profile, it)))
            }
            calculator.contributionQuarters(current.profile, today).forEach {
                take(calculator.computeContributions(current.profile, current.version, it))
            }
            calculator.hipaYears(current.profile, today).forEach { take(calculator.computeHipa(current.profile, current.version, it)) }
            RefreshSummary(computed, changes.size, changes.count { it.selfRevision }, null, changes)
        }

    /**
     * The accountant's period: the computation is stored as an [FilingState.EXTERNAL] shadow, without
     * any alert or notification. A version the owner already approved or filed in the app is kept as
     * it is; an open one (a task from before the setting) is replaced and its alerts are closed.
     */
    private fun reconcileExternal(
        c: ComputedFiling,
        attempt: Int = 1,
    ): FilingChange? {
        val latest = repo.versions(c.kind, c.periodStart).firstOrNull()
        if (latest == null) return change(repo.insert(c, 1, FilingState.EXTERNAL, revises = null), null)
        val unchanged = latest.state == FilingState.EXTERNAL && latest.inputsHash == c.inputsHash
        if (latest.state in FILED_IN_APP || unchanged) return null
        if (!supersede(latest, attempt)) return reconcileExternal(c, attempt + 1)
        val next = repo.insert(c, latest.version + 1, FilingState.EXTERNAL, revises = null)
        audit.record("system", AuditAction.FILING_SUPERSEDED, "filing", latest.id, mapOf("newFilingId" to next.id, "external" to true))
        announcements.withdraw(latest)
        return change(next, null)
    }

    /** Stores a new version when [c] differs from the latest; null when nothing changed. */
    private fun reconcile(
        c: ComputedFiling,
        causes: List<Text>,
        attempt: Int = 1,
    ): FilingChange? {
        val latest = repo.versions(c.kind, c.periodStart).firstOrNull()
        if (latest == null) {
            val first = repo.insert(c, 1, initialState(c), revises = null)
            announcements.announce(first)
            return change(first, null)
        }
        // A shadow becomes the app's own once the setting moves before it.
        if (latest.inputsHash == c.inputsHash && latest.state != FilingState.EXTERNAL) return null
        return when (latest.state) {
            // An approved version may already be filed by hand on NAV's site: it is kept, and the new
            // version revises it (filed instead of it, or as its self-revision).
            in REVISABLE -> {
                val check = if (c.blocked) null else revisionChecks.check(latest, c)
                val unchanged = if (check != null) !check.needed else latest.resultHash == c.resultHash
                if (unchanged) {
                    null
                } else {
                    val revision = repo.insert(c, latest.version + 1, initialState(c), revises = latest.id)
                    selfRevision(latest, revision, check, causes)
                }
            }

            else -> {
                if (!supersede(latest, attempt)) return reconcile(c, causes, attempt + 1)
                val next = repo.insert(c, latest.version + 1, initialState(c), revises = latest.revisesFilingId)
                audit.record("system", AuditAction.FILING_SUPERSEDED, "filing", latest.id, mapOf("newFilingId" to next.id))
                val revised = latest.revisesFilingId?.let(repo::get)?.takeIf { it.state in REVISABLE }
                if (latest.state == FilingState.BLOCKED && revised != null) {
                    // The blocked revision's alert promised to say, once it can be completed, whether it differs.
                    announcements.withdraw(latest)
                    selfRevision(revised, next, if (c.blocked) null else revisionChecks.check(revised, c), causes)
                } else {
                    // The blocked version's alert is about that version: a new one is announced on its own.
                    if (latest.state == FilingState.BLOCKED) announcements.withdraw(latest)
                    announcements.announce(next)
                    change(next, null)
                }
            }
        }
    }

    /**
     * Marks [latest] SUPERSEDED only while it is as this recomputation read it. A write that came in
     * between (the owner's approval, a submission) wins, and the period is reconciled again against
     * the version as it now is: false. Each retry follows a committed change of the row, so a few
     * are enough; more means something keeps changing it, and the run fails rather than guess.
     */
    private fun supersede(
        latest: Filing,
        attempt: Int,
    ): Boolean {
        if (repo.transition(latest.id, setOf(latest.state), FilingState.SUPERSEDED, latest.rowVersion)) return true
        check(attempt < MAX_RECONCILE_ATTEMPTS) { "${latest.kind} ${latest.periodStart} kept changing while it was recomputed" }
        return false
    }

    /** The alert and question of [revision], a new version of [submitted]; a blocked one says only what blocks it. */
    private fun selfRevision(
        submitted: Filing,
        revision: Filing,
        check: RevisionCheck?,
        causes: List<Text>,
    ): FilingChange {
        val alertId = announcements.flagSelfRevision(submitted, revision, check, causes)
        if (revision.state != FilingState.BLOCKED) announcements.announce(revision)
        return change(revision, alertId, selfRevision = true)
    }

    private fun change(
        f: Filing,
        alertId: AlertId?,
        selfRevision: Boolean = false,
    ) = FilingChange(f.id, f.kind, f.periodStart, f.periodEnd, f.version, selfRevision, alertId, f.formCode())

    private fun initialState(c: ComputedFiling): FilingState =
        when {
            c.blocked -> FilingState.BLOCKED
            !c.required -> FilingState.DRAFT
            else -> FilingState.AWAITING_APPROVAL
        }

    private companion object {
        /** A version kept when its inputs change: a new version revises it. */
        val REVISABLE = setOf(FilingState.APPROVED, FilingState.SUBMITTED, FilingState.ACCEPTED)

        /** The owner acted on these in the app; a later [ManagedFrom] does not undo that. */
        val FILED_IN_APP = setOf(FilingState.APPROVED, FilingState.SUBMITTED, FilingState.ACCEPTED, FilingState.REJECTED)

        /** How many times a period is reconciled again after a write that came in between. */
        const val MAX_RECONCILE_ATTEMPTS = 3
    }
}
