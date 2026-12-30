package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome

/**
 * One run of a job linking rows stored before partners existed: [checked] rows were worked out,
 * [linked] of them have a partner now (a name several partners share, or nothing printed, links
 * none); [more] while rows remain for another run.
 */
data class LinkBackfill(
    val checked: Int,
    val linked: Int,
    val more: Boolean,
) {
    /** The run's result as the job journal shows it: [key] with `{checked}` and `{linked}`. */
    fun outcome(key: String): JobOutcome =
        if (checked == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text(key, "checked" to checked, "linked" to linked))
}
