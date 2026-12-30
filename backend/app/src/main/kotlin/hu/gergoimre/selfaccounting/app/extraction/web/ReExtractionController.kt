package hu.gergoimre.selfaccounting.app.extraction.web

import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionAuthorities
import hu.gergoimre.selfaccounting.app.extraction.internal.InvoiceProposal
import hu.gergoimre.selfaccounting.app.extraction.internal.ReExtractionService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceAuthorities
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDetail
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDetails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceProposalId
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

data class ReExtractRequest(
    @field:Schema(
        description = "A note for the new reading, e.g. \"the total is on page 2\" (at most 500 characters)",
    ) val hint: String? = null,
)

@Schema(description = "The invoice after the proposal was accepted, with the fields taken and those left as they were")
data class AcceptedProposal(
    val invoice: InvoiceDetail,
    val taken: List<String>,
    val skipped: List<String>,
)

data class AcceptProposalRequest(
    @field:Schema(description = "The fields to take; omitted to accept in full (the owner's and NAV's values stay)") val fields:
        List<String>? = null,
)

@RestController
@RequestMapping("/api/v1/invoices/{invoiceId}")
class ReExtractionController(
    private val reExtraction: ReExtractionService,
    private val details: InvoiceDetails,
) {
    @Operation(summary = "Read the invoice's document again and propose the differences; nothing changes until accepted")
    @RequiresIdempotencyKey
    @HasAuthority(ExtractionAuthorities.RUN)
    @PostMapping("/re-extract")
    fun reExtract(
        @PathVariable invoiceId: UUID,
        @RequestBody(required = false) request: ReExtractRequest?,
    ): InvoiceProposal = reExtraction.propose(InvoiceId(invoiceId), request?.hint, Actor.current())

    @HasAuthority(InvoiceAuthorities.READ)
    @GetMapping("/proposals/{proposalId}")
    fun proposal(
        @PathVariable invoiceId: UUID,
        @PathVariable proposalId: UUID,
    ): InvoiceProposal = reExtraction.get(InvoiceId(invoiceId), InvoiceProposalId(proposalId))

    @Operation(summary = "Accept a re-extraction proposal in full or for the named fields; If-Match is the invoice's ETag")
    @RequiresIdempotencyKey
    @HasAuthority(InvoiceAuthorities.WRITE)
    @PostMapping("/proposals/{proposalId}/accept")
    fun accept(
        @PathVariable invoiceId: UUID,
        @PathVariable proposalId: UUID,
        @RequestBody(required = false) request: AcceptProposalRequest?,
        ifMatch: IfMatch,
    ): ResponseEntity<AcceptedProposal> =
        reExtraction.accept(InvoiceId(invoiceId), InvoiceProposalId(proposalId), request?.fields, Actor.current(), ifMatch).let {
            versioned(AcceptedProposal(details.of(it.invoice, it.filingImpact), it.taken, it.skipped), it.invoice.version)
        }
}
