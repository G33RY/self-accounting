package hu.gergoimre.selfaccounting.app.calendar.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.calendar.api.CalendarAuthorities
import hu.gergoimre.selfaccounting.app.calendar.api.CalendarError
import hu.gergoimre.selfaccounting.app.calendar.api.ObligationService
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** [key] is the obligation's key from `GET /api/v1/obligations` (`KIND:start..end`). */
data class ObligationDoneRequest(
    val key: String,
    val reason: String? = null,
)

/** Marks by hand the obligations the app cannot see done (e.g. the annual SZJA return, the chamber fee). */
@RestController
@RequestMapping("/api/v1/obligations")
class ObligationController(
    private val obligations: ObligationService,
) {
    @RequiresIdempotencyKey
    @HasAuthority(CalendarAuthorities.OBLIGATION_WRITE)
    @PostMapping("/done")
    fun done(
        @RequestBody request: ObligationDoneRequest,
    ) {
        val reason = request.reason?.takeIf { it.isNotBlank() } ?: throw CalendarError.OBLIGATION_REASON_REQUIRED.exception()
        obligations.markDone(request.key, reason, Actor.current())
    }

    @RequiresIdempotencyKey
    @HasAuthority(CalendarAuthorities.OBLIGATION_WRITE)
    @PostMapping("/undone")
    fun undone(
        @RequestBody request: ObligationDoneRequest,
    ) {
        obligations.undo(request.key, Actor.current())
    }
}
