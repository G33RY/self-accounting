package hu.gergoimre.selfaccounting.app.asset.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.asset.api.AssetAuthorities
import hu.gergoimre.selfaccounting.app.asset.api.AssetCreate
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineAdd
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.asset.api.AssetPatch
import hu.gergoimre.selfaccounting.app.asset.api.AssetView
import hu.gergoimre.selfaccounting.app.asset.internal.AssetLibrary
import hu.gergoimre.selfaccounting.app.audit.api.AuditEntry
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import io.swagger.v3.oas.annotations.Operation
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** The VAT asset register: the assets, the purchase lines they are made of, and their changes. */
@RestController
@RequestMapping("/api/v1/assets")
class AssetController(
    private val library: AssetLibrary,
) {
    @Operation(summary = "Every asset, oldest in use first, with its lines, deducted VAT and adjustment period")
    @HasAuthority(AssetAuthorities.READ)
    @GetMapping
    fun list(): List<AssetView> = library.list()

    @Operation(summary = "One asset")
    @HasAuthority(AssetAuthorities.READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): ResponseEntity<AssetView> = versioned(library.get(AssetId(id)))

    @Operation(summary = "The asset's changes, newest first")
    @HasAuthority(AssetAuthorities.READ)
    @GetMapping("/{id}/history")
    fun history(
        @PathVariable id: UUID,
    ): List<AuditEntry> = library.history(AssetId(id))

    @Operation(summary = "Make an asset of a purchase line that is in no other asset")
    @RequiresIdempotencyKey
    @HasAuthority(AssetAuthorities.WRITE)
    @PostMapping
    fun create(
        @RequestBody request: AssetCreate,
    ): ResponseEntity<AssetView> =
        library.create(request, Actor.current()).let {
            ResponseEntity
                .status(HttpStatus.CREATED)
                .eTag(ETagSupport.toETag(it.version))
                .body(it)
        }

    @Operation(summary = "Rename, re-date, re-kind or dispose of an asset, from the version shown")
    @HasAuthority(AssetAuthorities.WRITE)
    @PatchMapping("/{id}")
    fun patch(
        @PathVariable id: UUID,
        @RequestBody patch: AssetPatch,
        ifMatch: IfMatch,
    ): ResponseEntity<AssetView> = versioned(library.patch(AssetId(id), patch, Actor.current(), ifMatch))

    @Operation(summary = "Delete an asset entered by mistake, until a sale names it")
    @HasAuthority(AssetAuthorities.WRITE)
    @DeleteMapping("/{id}")
    fun delete(
        @PathVariable id: UUID,
    ): ResponseEntity<Unit> {
        library.delete(AssetId(id), Actor.current())
        return ResponseEntity.noContent().build()
    }

    @Operation(summary = "Add a further purchase line to an asset, such as an upgrade")
    @RequiresIdempotencyKey
    @HasAuthority(AssetAuthorities.WRITE)
    @PostMapping("/{id}/lines")
    fun addLine(
        @PathVariable id: UUID,
        @RequestBody request: AssetLineAdd,
    ): ResponseEntity<AssetView> = versioned(library.addLine(AssetId(id), request, Actor.current()))

    @Operation(summary = "Take a line off an asset")
    @HasAuthority(AssetAuthorities.WRITE)
    @DeleteMapping("/{id}/lines/{invoiceId}/{lineNo}")
    fun removeLine(
        @PathVariable id: UUID,
        @PathVariable invoiceId: UUID,
        @PathVariable lineNo: Int,
    ): ResponseEntity<AssetView> = versioned(library.removeLine(AssetId(id), AssetLineRef(invoiceId, lineNo), Actor.current()))

    @Operation(summary = "Settle a link a NAV re-read lost on an invoice, without linking a line again")
    @HasAuthority(AssetAuthorities.WRITE)
    @DeleteMapping("/{id}/lost-links/{invoiceId}")
    fun dismissLostLink(
        @PathVariable id: UUID,
        @PathVariable invoiceId: UUID,
    ): ResponseEntity<AssetView> = versioned(library.dismissLostLink(AssetId(id), invoiceId, Actor.current()))
}

private fun versioned(view: AssetView) = versioned(view, view.version)
