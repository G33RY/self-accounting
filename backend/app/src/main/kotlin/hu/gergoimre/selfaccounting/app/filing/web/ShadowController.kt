package hu.gergoimre.selfaccounting.app.filing.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.filing.api.FiguresRequest
import hu.gergoimre.selfaccounting.app.filing.api.FilingAuthorities
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparison
import hu.gergoimre.selfaccounting.app.filing.api.ShadowComparisons
import hu.gergoimre.selfaccounting.app.filing.api.ShadowPhase
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.AccountantFigures
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import io.swagger.v3.oas.annotations.Operation
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.util.UUID

/** The shadow phase: the accountant's returns compared with the app's own computation. */
@RestController
@RequestMapping("/api/v1/filings")
class ShadowController(
    private val shadow: ShadowComparisons,
) {
    @Operation(summary = "The shadow phase: every return the accountant files in the window, compared with the app's")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/shadow")
    fun phase(): ShadowPhase = shadow.phase()

    @Operation(summary = "One EXTERNAL return compared with what the accountant filed")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/shadow")
    fun comparison(
        @PathVariable id: UUID,
    ): ResponseEntity<ShadowComparison> = versioned(shadow.comparison(FilingId(id)))

    @Operation(summary = "What the accountant filed for an EXTERNAL return; 404 when nothing is recorded")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/accountant-figures")
    fun figures(
        @PathVariable id: UUID,
    ): ResponseEntity<AccountantFigures> {
        val figures = shadow.accountantFigures(FilingId(id)) ?: throw FilingError.SHADOW_NO_FIGURES.exception("id" to id)
        return versioned(figures, figures.version)
    }

    @Operation(summary = "Record (or confirm) the accountant's figures, typed by the owner; If-Match is accountantFiguresVersion")
    @HasAuthority(FilingAuthorities.WRITE)
    @PutMapping("/{id}/accountant-figures", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun record(
        @PathVariable id: UUID,
        @RequestBody request: FiguresRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<ShadowComparison> = versioned(shadow.record(FilingId(id), request, Actor.current(), ifMatch))

    @Operation(summary = "Attach the accountant's filed return, ÁNYK PDF or NAV receipt; Claude reads the key figures (AI-unverified)")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.WRITE)
    @PostMapping("/{id}/accountant-figures/document", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun attach(
        @PathVariable id: UUID,
        @RequestPart("file") file: MultipartFile,
    ): ShadowComparison = shadow.attach(FilingId(id), IncomingFile(file.bytes, file.originalFilename, file.contentType), Actor.current())
}

/** A comparison carries the ETag of the accountant's figures, the resource PUT accountant-figures writes. */
private fun versioned(comparison: ShadowComparison) = versioned(comparison, comparison.accountantFiguresVersion)
