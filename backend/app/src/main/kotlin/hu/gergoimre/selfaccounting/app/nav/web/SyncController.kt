package hu.gergoimre.selfaccounting.app.nav.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.nav.api.NavAuthorities
import hu.gergoimre.selfaccounting.app.nav.internal.NavJobs
import hu.gergoimre.selfaccounting.app.nav.internal.NavSyncService
import hu.gergoimre.selfaccounting.app.platform.common.asError
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.JobStarted
import hu.gergoimre.selfaccounting.app.platform.jobs.accepted
import io.swagger.v3.oas.annotations.Operation
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/sync")
class SyncController(
    private val jobs: JobRequests,
    private val nav: NavSyncService,
) {
    /** A press that cannot sync says why at once, instead of starting a run that only records a skip. */
    @Operation(summary = "Start the NAV sync; 409 with the reason when NAV is not connected or there is no profile, or while one runs")
    @RequiresIdempotencyKey
    @HasAuthority(NavAuthorities.SYNC)
    @PostMapping("/nav")
    fun nav(): ResponseEntity<JobStarted> {
        nav.cannotRun()?.let { throw it.asError(HttpStatus.CONFLICT.value()) }
        return jobs.start(NavJobs.NAV_SYNC).accepted()
    }
}
