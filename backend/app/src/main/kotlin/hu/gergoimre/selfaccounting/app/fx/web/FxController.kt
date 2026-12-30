package hu.gergoimre.selfaccounting.app.fx.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.fx.api.FxAuthorities
import hu.gergoimre.selfaccounting.app.fx.api.FxRate
import hu.gergoimre.selfaccounting.app.fx.api.FxRateService
import hu.gergoimre.selfaccounting.app.fx.internal.FxJobs
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.JobStarted
import hu.gergoimre.selfaccounting.app.platform.jobs.accepted
import io.swagger.v3.oas.annotations.Operation
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

@RestController
@RequestMapping("/api/v1/fx-rates")
class FxController(
    private val fx: FxRateService,
    private val jobs: JobRequests,
) {
    @HasAuthority(FxAuthorities.READ)
    @GetMapping
    fun list(
        @RequestParam(required = false) currency: String?,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): List<FxRate> = fx.list(currency, from, to)

    @Operation(summary = "Start fetching the MNB rates stored items need and the table lacks; 409 jobs.already_running while it runs")
    @RequiresIdempotencyKey
    @HasAuthority(FxAuthorities.WRITE)
    @PostMapping("/backfill")
    fun backfill(): ResponseEntity<JobStarted> = jobs.start(FxJobs.MNB_RATES_BACKFILL).accepted()
}
