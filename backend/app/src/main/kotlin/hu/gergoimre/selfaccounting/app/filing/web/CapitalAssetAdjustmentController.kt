package hu.gergoimre.selfaccounting.app.filing.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAdjustments
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAnswer
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetAnswerState
import hu.gergoimre.selfaccounting.app.filing.api.CapitalAssetQuestion
import hu.gergoimre.selfaccounting.app.filing.api.FilingAuthorities
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import io.swagger.v3.oas.annotations.Operation
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

/** The capital asset questions of the VAT returns (rows 35 and 75, Áfa tv. 135–136. §) and the owner's answers. */
@RestController
@RequestMapping("/api/v1/filings")
class CapitalAssetAdjustmentController(
    private val adjustments: CapitalAssetAdjustments,
) {
    @Operation(summary = "The capital asset questions a VAT return waits for: leaving the VAT scheme, or selling an asset of the library")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/capital-asset-adjustments")
    fun questions(
        @PathVariable id: UUID,
    ): List<CapitalAssetQuestion> = adjustments.of(FilingId(id))

    @Operation(summary = "Answer the question of leaving the VAT scheme on exitDate, the first day of the exemption")
    @HasAuthority(FilingAuthorities.WRITE)
    @PutMapping("/capital-asset-adjustments/{exitDate}")
    fun answerSchemeExit(
        @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) exitDate: LocalDate,
        @RequestBody answer: CapitalAssetAnswer,
        ifMatch: IfMatch,
    ): ResponseEntity<CapitalAssetAnswerState> = versioned(adjustments.answerSchemeExit(exitDate, answer, Actor.current(), ifMatch))

    @Operation(summary = "Answer the question of selling asset assetId on sale invoice saleInvoiceId")
    @HasAuthority(FilingAuthorities.WRITE)
    @PutMapping("/capital-asset-adjustments/sales/{assetId}/{saleInvoiceId}")
    fun answerAssetSale(
        @PathVariable assetId: UUID,
        @PathVariable saleInvoiceId: UUID,
        @RequestBody answer: CapitalAssetAnswer,
        ifMatch: IfMatch,
    ): ResponseEntity<CapitalAssetAnswerState> =
        versioned(adjustments.answerAssetSale(AssetId(assetId), InvoiceId(saleInvoiceId), answer, Actor.current(), ifMatch))
}

private fun versioned(state: CapitalAssetAnswerState) = versioned(state, state.version)
