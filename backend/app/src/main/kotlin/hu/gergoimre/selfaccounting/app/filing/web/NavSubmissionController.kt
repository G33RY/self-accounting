package hu.gergoimre.selfaccounting.app.filing.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.filing.api.EafaSubmitCommands
import hu.gergoimre.selfaccounting.app.filing.api.FilingAuthorities
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionService
import hu.gergoimre.selfaccounting.app.filing.api.NavSubmissionView
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@Schema(description = "The owner's command to file the checked return with NAV")
data class NavSubmitRequest(
    @field:Schema(description = "Must be exactly SUBMIT: filing with NAV cannot be undone") val confirm: String? = null,
)

data class NavCorrectionRequest(
    @field:Schema(description = "The 10-digit bar code of NAV's letter asking for the correction") val barCode: String,
)

/** A filing version's NAV submission (docs/eafa-m2m.md): its state, and the owner's submit, skip, re-check and NAV correction. */
@RestController
@RequestMapping("/api/v1/filings")
class NavSubmissionController(
    private val filings: FilingService,
    private val navSubmissions: NavSubmissionService,
    private val navSubmitCommands: EafaSubmitCommands,
) {
    @Operation(summary = "NAV submission of this version: whether it is offered, each document's state at NAV, and what can be done next")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/nav-submission")
    fun navSubmission(
        @PathVariable id: UUID,
    ): ResponseEntity<NavSubmissionView> = withFilingVersion(id, navSubmissions.view(FilingId(id)))

    @Operation(
        summary =
            "File the checked return with NAV (the VAT return, then its A60). Only on the owner's command, with confirm=SUBMIT; " +
                "it cannot be undone. 409 when NAV has not checked it yet or it is already submitted or being submitted",
    )
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.NAV_SUBMIT)
    @PostMapping("/{id}/nav-submission/submit")
    fun submitToNav(
        @PathVariable id: UUID,
        @RequestBody request: NavSubmitRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<NavSubmissionView> {
        navSubmitCommands.submitFromWeb(FilingId(id), request.confirm, ifMatch, Actor.current())
        return withFilingVersion(id, navSubmissions.view(FilingId(id)))
    }

    @Operation(summary = "Don't submit this version through the app; it stays approved for filing by hand")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/nav-submission/skip")
    fun skipNavSubmission(
        @PathVariable id: UUID,
        ifMatch: IfMatch,
    ): ResponseEntity<NavSubmissionView> = withFilingVersion(id, navSubmissions.skip(FilingId(id), Actor.current(), ifMatch))

    @Operation(summary = "Use NAV submission again for this version, unless it was marked submitted by hand")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/nav-submission/unskip")
    fun undoSkipNavSubmission(
        @PathVariable id: UUID,
        ifMatch: IfMatch,
    ): ResponseEntity<NavSubmissionView> = withFilingVersion(id, navSubmissions.undoSkip(FilingId(id), Actor.current(), ifMatch))

    @Operation(
        summary = "Check with NAV again: prepare a blocked, failed or expired document afresh, or ask NAV what became of a submission",
    )
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/nav-submission/recheck")
    fun recheckNavSubmission(
        @PathVariable id: UUID,
        ifMatch: IfMatch,
    ): ResponseEntity<NavSubmissionView> = withFilingVersion(id, navSubmissions.recheck(FilingId(id), Actor.current(), ifMatch))

    @Operation(summary = "NAV asked for this correction: prepare the VAT return again as NAV's requested correction, with its bar code")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/nav-submission/nav-correction")
    fun navCorrection(
        @PathVariable id: UUID,
        @RequestBody request: NavCorrectionRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<NavSubmissionView> =
        withFilingVersion(id, navSubmissions.navCorrection(FilingId(id), request.barCode, Actor.current(), ifMatch))

    /** A NAV submission answer carries the filing's ETag, so the page's next write sends the current one. */
    private fun withFilingVersion(
        id: UUID,
        view: NavSubmissionView,
    ) = versioned(view, filings.get(FilingId(id)).rowVersion)
}
