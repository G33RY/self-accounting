package hu.gergoimre.selfaccounting.app.filing.web

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonUnwrapped
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingAuthorities
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingPaymentMatch
import hu.gergoimre.selfaccounting.app.filing.api.FilingPaymentService
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.HipaAdvance
import hu.gergoimre.selfaccounting.app.filing.api.HipaAdvances
import hu.gergoimre.selfaccounting.app.filing.internal.FilingJobs
import hu.gergoimre.selfaccounting.app.filing.internal.manual.FilingGuide
import hu.gergoimre.selfaccounting.app.filing.internal.manual.FilingGuides
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.requireHuf
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.JobStarted
import hu.gergoimre.selfaccounting.app.platform.jobs.accepted
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.math.BigDecimal
import java.util.UUID

/** [confirmation] is required, verbatim, when the filing relies on provisional rule values. */
data class ApproveRequest(
    val confirmation: String? = null,
)

data class SubmittedRequest(
    @field:Schema(description = "NAV's érkeztetési szám (required)") val submissionRef: String? = null,
)

data class PaidRequest(
    @field:Schema(description = "In HUF; null means the filing's payable amount") val amountHuf: Money? = null,
)

data class ResultRequest(
    val accepted: Boolean,
)

data class HipaAdvanceRequest(
    @field:Schema(description = "In HUF") val amountHuf: Money,
)

@Schema(description = "An invoice a filing version was computed from")
data class InputInvoice(
    val id: InvoiceId,
    val invoiceNumber: String?,
    val supplierName: String?,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val grossAmount: BigDecimal?,
    val currency: String?,
    val verification: Verification,
    @field:Schema(description = "The invoice's page in the app") val link: String,
)

@Schema(description = "A filing version with the invoices it was computed from")
data class FilingDetail(
    @get:JsonUnwrapped val filing: Filing,
    val inputInvoices: List<InputInvoice>,
    @field:Schema(description = "The inputs only Claude has read (AI_UNVERIFIED): the return cannot be completed until they are confirmed")
    val unverifiedInvoiceIds: List<InvoiceId>,
)

@RestController
@RequestMapping("/api/v1/filings")
class FilingController(
    private val filings: FilingService,
    private val hipaAdvances: HipaAdvances,
    private val guides: FilingGuides,
    private val payments: FilingPaymentService,
    private val invoices: Invoices,
    private val props: AppProperties,
    private val jobs: JobRequests,
) {
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping
    fun list(
        @RequestParam(required = false) kind: FilingKind?,
        @RequestParam(defaultValue = "false") includeSuperseded: Boolean,
    ): List<Filing> = filings.list(kind, includeSuperseded)

    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): ResponseEntity<FilingDetail> {
        val filing = filings.get(FilingId(id))
        val inputs =
            invoices.findAll(filing.inputInvoiceIds).map {
                InputInvoice(
                    it.id,
                    it.invoiceNumber,
                    it.supplierName,
                    it.grossAmount,
                    it.currency,
                    it.verification,
                    "${props.publicUrl.trimEnd('/')}/documents/invoice/${it.id}",
                )
            }
        val unverified = inputs.filter { it.verification == Verification.AI_UNVERIFIED }.map { it.id }
        return versioned(FilingDetail(filing, inputs, unverified), filing.rowVersion)
    }

    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/versions")
    fun versions(
        @PathVariable id: UUID,
    ): List<Filing> = filings.versions(FilingId(id))

    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.APPROVE)
    @PostMapping("/{id}/approve")
    fun approve(
        @PathVariable id: UUID,
        @RequestBody(required = false) request: ApproveRequest?,
        ifMatch: IfMatch,
    ): ResponseEntity<Filing> =
        versioned(
            filings.approve(FilingId(id), via = "WEB", actor = Actor.current(), confirmation = request?.confirmation, ifMatch = ifMatch),
        )

    @Operation(summary = "Mark a return submitted by hand, with NAV's érkeztetési szám")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/mark-submitted", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun markSubmitted(
        @PathVariable id: UUID,
        @RequestBody(required = false) request: SubmittedRequest?,
        ifMatch: IfMatch,
    ): ResponseEntity<Filing> =
        versioned(filings.markSubmitted(FilingId(id), request?.submissionRef, Actor.current(), receipt = null, ifMatch))

    @Operation(summary = "Mark a return submitted by hand, with NAV's érkeztetési szám and the receipt PDF")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/mark-submitted", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun markSubmittedWithReceipt(
        @PathVariable id: UUID,
        @RequestPart("submissionRef") submissionRef: String,
        @RequestPart("receipt", required = false) receipt: MultipartFile?,
        ifMatch: IfMatch,
    ): ResponseEntity<Filing> =
        versioned(
            filings.markSubmitted(
                FilingId(id),
                submissionRef,
                Actor.current(),
                receipt?.let {
                    IncomingFile(it.bytes, it.originalFilename, it.contentType)
                },
                ifMatch,
            ),
        )

    @Operation(
        summary = "Step-by-step guide for filing an approved return by hand: where, every row with its value, and what eÁFA pre-fills",
    )
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/guide")
    fun guide(
        @PathVariable id: UUID,
    ): FilingGuide = guides.forFiling(FilingId(id))

    @Operation(summary = "The approved VAT return as an ÁNYK XML (2665A) to load into ÁNYK; 409 with the reason when none can be offered")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/anyk-xml", produces = [MediaType.APPLICATION_XML_VALUE])
    fun anykXml(
        @PathVariable id: UUID,
    ): ResponseEntity<ByteArray> {
        val export = guides.anykXml(FilingId(id))
        return ResponseEntity
            .ok()
            .header(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition
                    .attachment()
                    .filename(export.fileName)
                    .build()
                    .toString(),
            ).contentType(MediaType.APPLICATION_XML)
            .body(export.xml.toByteArray(Charsets.UTF_8))
    }

    @Operation(summary = "The yearly personal income tax (SZJA) figures of the flat-rate business, for e-SZJA")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/annual-income-tax/{year}/guide")
    fun annualIncomeTaxGuide(
        @PathVariable year: Int,
    ): FilingGuide = guides.annualIncomeTax(year)

    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/mark-result")
    fun markResult(
        @PathVariable id: UUID,
        @RequestBody request: ResultRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<Filing> = versioned(filings.markAccepted(FilingId(id), request.accepted, Actor.current(), ifMatch))

    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.SUBMIT)
    @PostMapping("/{id}/mark-paid")
    fun markPaid(
        @PathVariable id: UUID,
        @RequestBody(required = false) request: PaidRequest?,
        ifMatch: IfMatch,
    ): ResponseEntity<Filing> =
        versioned(filings.markPaid(FilingId(id), request?.amountHuf?.requireHuf("amountHuf"), Actor.current(), ifMatch))

    /** The bank debits matched to the filing's payment lines. */
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/{id}/payment-matches")
    fun paymentMatches(
        @PathVariable id: UUID,
    ): List<FilingPaymentMatch> = payments.matches(filings.get(FilingId(id)).id)

    @Operation(summary = "Start matching tax debits to filings; 409 jobs.already_running while it runs")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.WRITE)
    @PostMapping("/match-payments")
    fun matchPayments(): ResponseEntity<JobStarted> = jobs.start(FilingJobs.TAX_PAYMENT_MATCHING).accepted()

    @Operation(summary = "The HIPA advance recorded for a year; amountHuf is null and the version 0 while none is")
    @HasAuthority(FilingAuthorities.READ)
    @GetMapping("/hipa-advance/{year}")
    fun hipaAdvance(
        @PathVariable year: Int,
    ): ResponseEntity<HipaAdvance> = versioned(hipaAdvances.get(year))

    /** The HIPA advance paid for [year] (Htv. 39/A. § (9)); the year's HIPA return waits for it. */
    @HasAuthority(FilingAuthorities.WRITE)
    @PutMapping("/hipa-advance/{year}")
    fun setHipaAdvance(
        @PathVariable year: Int,
        @RequestBody request: HipaAdvanceRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<HipaAdvance> =
        versioned(hipaAdvances.setPaid(year, request.amountHuf.requireHuf("amountHuf").amount, Actor.current(), ifMatch))

    @Operation(summary = "Start recalculating the returns; 409 jobs.already_running while it runs")
    @RequiresIdempotencyKey
    @HasAuthority(FilingAuthorities.WRITE)
    @PostMapping("/refresh")
    fun refresh(): ResponseEntity<JobStarted> = jobs.start(FilingJobs.FILINGS_REFRESH).accepted()
}

private fun versioned(filing: Filing) = versioned(filing, filing.rowVersion)

private fun versioned(advance: HipaAdvance) = versioned(advance, advance.version)
