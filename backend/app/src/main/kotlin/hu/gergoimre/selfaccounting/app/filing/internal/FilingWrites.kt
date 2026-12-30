package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch

/** The filing [id]; 404 when there is none. */
fun FilingRepository.existing(id: FilingId): Filing = get(id) ?: throw FilingError.NOT_FOUND.exception("id" to id)

/**
 * After a guarded update: every update raises `row_version`, so a conditional one that changed no
 * row lost a race to another write (409); an unconditional one failed for [otherwise]'s reason.
 */
inline fun requireUpdated(
    ok: Boolean,
    expectedRowVersion: Int?,
    otherwise: () -> Nothing,
) {
    if (ok) return
    if (expectedRowVersion != null) IfMatch.lostRace(expectedRowVersion)
    otherwise()
}
