package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.eafa.EafaSubmissions
import hu.gergoimre.selfaccounting.app.filing.internal.existing
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

/**
 * NAV submission of a filing version as the web and Telegram see it, except the submit command
 * ([EafaSubmitCommands]): its view, skipping it, undoing a skip, "Check with NAV again" and a
 * NAV-requested correction. None of these files anything.
 */
@Service
class NavSubmissionService(
    private val repo: FilingRepository,
    private val submissions: EafaSubmissions,
    private val tx: TransactionTemplate,
) {
    fun view(id: FilingId): NavSubmissionView = submissions.view(repo.existing(id))

    /** "Don't submit through the app"; Telegram's skip button passes no [ifMatch]. */
    fun skip(
        id: FilingId,
        actor: String,
        ifMatch: IfMatch?,
    ): NavSubmissionView = write(id, ifMatch) { submissions.skip(it, actor) }

    fun undoSkip(
        id: FilingId,
        actor: String,
        ifMatch: IfMatch,
    ): NavSubmissionView = write(id, ifMatch) { submissions.undoSkip(it, actor) }

    fun recheck(
        id: FilingId,
        actor: String,
        ifMatch: IfMatch,
    ): NavSubmissionView = write(id, ifMatch) { submissions.recheck(it, actor) }

    /** "NAV asked for this correction", with the bar code of NAV's letter. */
    fun navCorrection(
        id: FilingId,
        barCode: String,
        actor: String,
        ifMatch: IfMatch,
    ): NavSubmissionView = write(id, ifMatch) { submissions.navCorrection(it, barCode, actor) }

    private fun write(
        id: FilingId,
        ifMatch: IfMatch?,
        change: (Filing) -> Unit,
    ): NavSubmissionView {
        tx.executeWithoutResult {
            val filing = repo.existing(id)
            ifMatch?.check(filing.rowVersion)
            change(filing)
        }
        return view(id)
    }
}
