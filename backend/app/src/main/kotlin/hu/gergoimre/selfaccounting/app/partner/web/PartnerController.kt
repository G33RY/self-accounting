package hu.gergoimre.selfaccounting.app.partner.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.partner.api.DecisionsUpdate
import hu.gergoimre.selfaccounting.app.partner.api.Granularity
import hu.gergoimre.selfaccounting.app.partner.api.IdentifierInput
import hu.gergoimre.selfaccounting.app.partner.api.MergeRequest
import hu.gergoimre.selfaccounting.app.partner.api.PartnerAnalytics
import hu.gergoimre.selfaccounting.app.partner.api.PartnerAnalyticsService
import hu.gergoimre.selfaccounting.app.partner.api.PartnerAuthorities
import hu.gergoimre.selfaccounting.app.partner.api.PartnerCreate
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDetail
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerKind
import hu.gergoimre.selfaccounting.app.partner.api.PartnerPatch
import hu.gergoimre.selfaccounting.app.partner.api.PartnerSummary
import hu.gergoimre.selfaccounting.app.partner.api.SplitRequest
import hu.gergoimre.selfaccounting.app.partner.api.TopPartners
import hu.gergoimre.selfaccounting.app.partner.api.TradeDirection
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerDirectory
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerEdits
import hu.gergoimre.selfaccounting.app.partner.internal.PartnerMerges
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import io.swagger.v3.oas.annotations.Operation
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/partners")
class PartnerController(
    private val directory: PartnerDirectory,
    private val edits: PartnerEdits,
    private val merges: PartnerMerges,
    private val decisions: PartnerDecisions,
    private val analytics: PartnerAnalyticsService,
) {
    @Operation(summary = "The partners in name order; q matches a name or any tax number, role the side they trade on")
    @HasAuthority(PartnerAuthorities.READ)
    @GetMapping
    fun list(
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) role: TradeDirection?,
        @RequestParam(required = false) kind: PartnerKind?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "${Pages.DEFAULT_SIZE}") size: Int,
    ): PageResponse<PartnerSummary> = directory.page(q, role, kind, cursor, size)

    @Operation(summary = "The year's largest suppliers (gross) or customers (net)")
    @HasAuthority(PartnerAuthorities.READ)
    @GetMapping("/top")
    fun top(
        @RequestParam year: Int,
        @RequestParam direction: TradeDirection,
        @RequestParam(defaultValue = "5") limit: Int,
    ): TopPartners = directory.top(year, direction, limit)

    @Operation(summary = "A partner; a merged one answers with mergedInto, the partner it became part of")
    @HasAuthority(PartnerAuthorities.READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): ResponseEntity<PartnerDetail> = directory.get(PartnerId(id)).let { versioned(it, it.version) }

    @Operation(summary = "A partner the owner makes; a tax number another partner holds is refused with that partner named")
    @RequiresIdempotencyKey
    @HasAuthority(PartnerAuthorities.WRITE)
    @PostMapping
    fun create(
        @RequestBody request: PartnerCreate,
    ): ResponseEntity<PartnerDetail> =
        edits.create(request, Actor.current()).let {
            ResponseEntity
                .status(HttpStatus.CREATED)
                .eTag(ETagSupport.toETag(it.version))
                .body(it)
        }

    @Operation(summary = "The owner's name, kind, country, address or note; invoices keep what they printed")
    @HasAuthority(PartnerAuthorities.WRITE)
    @PatchMapping("/{id}")
    fun patch(
        @PathVariable id: UUID,
        @RequestBody patch: PartnerPatch,
        ifMatch: IfMatch,
    ): ResponseEntity<PartnerDetail> = edits.patch(PartnerId(id), patch, Actor.current(), ifMatch).let { versioned(it, it.version) }

    @RequiresIdempotencyKey
    @HasAuthority(PartnerAuthorities.WRITE)
    @PostMapping("/{id}/identifiers")
    fun addIdentifier(
        @PathVariable id: UUID,
        @RequestBody input: IdentifierInput,
        ifMatch: IfMatch,
    ): ResponseEntity<PartnerDetail> = edits.addIdentifier(PartnerId(id), input, Actor.current(), ifMatch).let { versioned(it, it.version) }

    @RequiresIdempotencyKey
    @HasAuthority(PartnerAuthorities.WRITE)
    @PostMapping("/{id}/identifiers/{identifierId}/remove")
    fun removeIdentifier(
        @PathVariable id: UUID,
        @PathVariable identifierId: UUID,
        ifMatch: IfMatch,
    ): ResponseEntity<PartnerDetail> =
        edits.removeIdentifier(PartnerId(id), identifierId, Actor.current(), ifMatch).let { versioned(it, it.version) }

    @Operation(summary = "Looks the partner's tax number up at NAV again, after its lookup gave up; the next sweep makes it")
    @RequiresIdempotencyKey
    @HasAuthority(PartnerAuthorities.WRITE)
    @PostMapping("/{id}/taxpayer-lookup")
    fun lookUpTaxpayerAgain(
        @PathVariable id: UUID,
        ifMatch: IfMatch,
    ): ResponseEntity<PartnerDetail> = edits.lookUpTaxpayerAgain(PartnerId(id), Actor.current(), ifMatch).let { versioned(it, it.version) }

    @Operation(summary = "Sets or clears the owner's decisions; open invoices and bank rows are sorted again in the background")
    @HasAuthority(PartnerAuthorities.WRITE)
    @PutMapping("/{id}/decisions")
    fun decisions(
        @PathVariable id: UUID,
        @RequestBody update: DecisionsUpdate,
        ifMatch: IfMatch,
    ): ResponseEntity<PartnerDetail> {
        decisions.update(PartnerId(id), update, Actor.current(), ifMatch)
        return directory.get(PartnerId(id)).let { versioned(it, it.version) }
    }

    @Operation(summary = "Merges absorbedId into this partner; decisions both hold differently need a keep choice")
    @RequiresIdempotencyKey
    @HasAuthority(PartnerAuthorities.WRITE)
    @PostMapping("/{id}/merge")
    fun merge(
        @PathVariable id: UUID,
        @RequestBody request: MergeRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<PartnerDetail> {
        merges.merge(PartnerId(id), PartnerId(request.absorbedId), request.keep, Actor.current(), ifMatch, request.absorbedVersion)
        return directory.get(PartnerId(id)).let { versioned(it, it.version) }
    }

    @Operation(summary = "Splits a new partner off with the chosen invoices and identifiers: the undo of a wrong merge")
    @RequiresIdempotencyKey
    @HasAuthority(PartnerAuthorities.WRITE)
    @PostMapping("/{id}/split")
    fun split(
        @PathVariable id: UUID,
        @RequestBody request: SplitRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<PartnerDetail> =
        directory
            .get(
                merges.split(PartnerId(id), request.displayName, request.invoiceIds, request.identifierIds, Actor.current(), ifMatch),
            ).let {
                ResponseEntity
                    .status(HttpStatus.CREATED)
                    .eTag(ETagSupport.toETag(it.version))
                    .body(it)
            }

    @Operation(summary = "The partner's figures by issue date over at most five years")
    @HasAuthority(PartnerAuthorities.READ)
    @GetMapping("/{id}/analytics")
    fun analytics(
        @PathVariable id: UUID,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
        @RequestParam(defaultValue = "MONTH") granularity: Granularity,
    ): PartnerAnalytics = analytics.analytics(PartnerId(id), from, to, granularity)
}
