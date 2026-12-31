package hu.gergoimre.selfaccounting.app.invoice.web

import com.fasterxml.jackson.annotation.JsonUnwrapped
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.security.authz.HasAuthority
import hu.gergoimre.platform.web.idempotency.RequiresIdempotencyKey
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.invoice.api.ByHandDraft
import hu.gergoimre.selfaccounting.app.invoice.api.CashPaymentId
import hu.gergoimre.selfaccounting.app.invoice.api.CashPaymentService
import hu.gergoimre.selfaccounting.app.invoice.api.FilingImpact
import hu.gergoimre.selfaccounting.app.invoice.api.ImpactOutcome
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceAuthorities
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceCheck
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDetail
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDetails
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceError
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFilter
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLineAssetMark
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceList
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceReview
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.app.platform.web.Pages
import hu.gergoimre.selfaccounting.app.platform.web.versioned
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Schema
import org.springdoc.core.annotations.ParameterObject
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.time.LocalDate
import java.util.UUID

data class ConfirmRequest(
    @field:Schema(description = "Confirm although a blocking check fails; needs a reason")
    val override: Boolean = false,
    @field:Schema(description = "Why the invoice is right anyway; required with override")
    val reason: String? = null,
)

/** The invoice list's query parameters; each one given narrows the list. */
data class InvoiceListParams(
    val status: InvoiceStatus? = null,
    val verification: Verification? = null,
    @param:DateTimeFormat(iso = DateTimeFormat.ISO.DATE) val from: LocalDate? = null,
    @param:DateTimeFormat(iso = DateTimeFormat.ISO.DATE) val to: LocalDate? = null,
    val partnerId: UUID? = null,
    val direction: InvoiceDirection? = null,
    @field:Schema(description = "Only invoices not cancelled that no bank row pays yet") val unpaid: Boolean = false,
    @field:Schema(description = "Part of the invoice number or a printed name") val q: String? = null,
    @field:Schema(description = "Only the invoices the dashboard counts in invoicesToCheck") val toCheck: Boolean = false,
) {
    fun toFilter() =
        InvoiceFilter(status, verification, from, to, partnerId?.let(::PartnerId), direction, unpaid, q?.trim()?.ifEmpty { null }, toCheck)
}

@Schema(description = "A cash payment the owner received for a sales invoice")
data class CashPaymentRequest(
    @field:Schema(description = "The day the money was received") val date: LocalDate,
    @field:Schema(description = "In the invoice's currency; at most what is still unpaid (cashPayments.open)") val amount: Money,
    @field:Schema(
        description =
            "The owner confirms a day before the invoice's issue date (paid in advance); without it such a day is refused " +
                "with error.invoice.cashBeforeIssue",
    )
    val beforeIssueConfirmed: Boolean = false,
)

@RestController
@RequestMapping("/api/v1/invoices")
class InvoiceController(
    private val invoices: InvoiceService,
    private val list: InvoiceList,
    private val details: InvoiceDetails,
    private val cash: CashPaymentService,
) {
    @HasAuthority(InvoiceAuthorities.READ)
    @GetMapping
    fun list(
        @ParameterObject filter: InvoiceListParams,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(defaultValue = "${Pages.DEFAULT_SIZE}") size: Int,
    ): PageResponse<Invoice> = list.page(filter.toFilter(), cursor, size)

    @HasAuthority(InvoiceAuthorities.READ)
    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
    ): ResponseEntity<InvoiceDetail> = invoices.get(InvoiceId(id)).let { versioned(details.of(it), it.version) }

    @Operation(
        summary =
            "Start an invoice by hand from its file (multipart part `file`): the file is stored but not read, and an empty " +
                "draft of it is made. The same file again answers the invoice already made from it.",
    )
    @RequiresIdempotencyKey
    @HasAuthority(InvoiceAuthorities.WRITE)
    @PostMapping("/by-hand", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun byHand(
        @RequestPart("file") file: MultipartFile,
    ): ByHandDraft = invoices.startByHand(IncomingFile(file.bytes, file.originalFilename, file.contentType), Actor.current())

    @Operation(summary = "Correct an invoice; a value NAV reported needs a reason. The returns are recomputed at once.")
    @HasAuthority(InvoiceAuthorities.WRITE)
    @PatchMapping("/{id}")
    fun patch(
        @PathVariable id: UUID,
        @RequestBody patch: InvoicePatch,
        ifMatch: IfMatch,
    ): ResponseEntity<InvoiceDetail> =
        invoices.patch(InvoiceId(id), patch, Actor.current(), ifMatch).let {
            versioned(details.of(it.invoice, it.filingImpact), it.invoice.version)
        }

    @Operation(
        summary =
            "Set one line's asset mark: the asset a sale line sells, or that the line is no asset. Changes nothing else on " +
                "the invoice; the returns are recomputed at once.",
    )
    @HasAuthority(InvoiceAuthorities.WRITE)
    @PutMapping("/{id}/lines/{lineNo}/asset-mark")
    fun markAsset(
        @PathVariable id: UUID,
        @PathVariable lineNo: Int,
        @RequestBody mark: InvoiceLineAssetMark,
        ifMatch: IfMatch,
    ): ResponseEntity<InvoiceDetail> =
        invoices.markAsset(InvoiceId(id), lineNo, mark, Actor.current(), ifMatch).let {
            versioned(details.of(it.invoice, it.filingImpact), it.invoice.version)
        }

    @Operation(summary = "Confirm the invoice's data; refused while a blocking check fails unless override is set with a reason")
    @RequiresIdempotencyKey
    @HasAuthority(InvoiceAuthorities.WRITE)
    @PostMapping("/{id}/confirm")
    fun confirm(
        @PathVariable("id") rawId: UUID,
        @RequestBody(required = false) request: ConfirmRequest?,
        ifMatch: IfMatch,
    ): ResponseEntity<InvoiceDetail> {
        val id = InvoiceId(rawId)
        val override = request?.override == true
        val reason = request?.reason?.trim()?.takeIf { it.isNotEmpty() }
        if (override && reason == null) throw InvoiceError.OVERRIDE_NEEDS_REASON.exception("id" to id)
        return invoices.confirm(id, if (override) reason else null, via = "WEB", actor = Actor.current(), ifMatch = ifMatch).let {
            versioned(details.of(it.invoice, it.filingImpact), it.invoice.version)
        }
    }

    @Operation(
        summary =
            "Record money received in cash for a sales invoice: revenue on that day like a bank credit. " +
                "Refused above what is still unpaid. The returns are recomputed at once.",
    )
    @RequiresIdempotencyKey
    @HasAuthority(InvoiceAuthorities.WRITE)
    @PostMapping("/{id}/cash-payments")
    fun recordCash(
        @PathVariable id: UUID,
        @RequestBody request: CashPaymentRequest,
        ifMatch: IfMatch,
    ): ResponseEntity<InvoiceDetail> =
        cash.record(InvoiceId(id), request.date, request.amount, request.beforeIssueConfirmed, Actor.current(), ifMatch).let {
            versioned(details.of(it.invoice, it.filingImpact), it.invoice.version)
        }

    @Operation(summary = "Remove a cash payment; the returns are recomputed at once")
    @RequiresIdempotencyKey
    @HasAuthority(InvoiceAuthorities.WRITE)
    @PostMapping("/{id}/cash-payments/{paymentId}/remove")
    fun removeCash(
        @PathVariable id: UUID,
        @PathVariable paymentId: UUID,
        ifMatch: IfMatch,
    ): ResponseEntity<InvoiceDetail> =
        cash.remove(InvoiceId(id), CashPaymentId(paymentId), Actor.current(), ifMatch).let {
            versioned(details.of(it.invoice, it.filingImpact), it.invoice.version)
        }
}
