package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.calendar.ObligationKind
import hu.gergoimre.selfaccounting.core.classify.TaxType
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * [EXTERNAL]: a period before the app took over ([hu.gergoimre.selfaccounting.app.settings.api.ManagedFrom]),
 * filed by the accountant. Its figures are the app's own computation, kept as a shadow for comparison;
 * it is never approved, paid or announced.
 */
enum class FilingState { DRAFT, BLOCKED, AWAITING_APPROVAL, APPROVED, SUBMITTED, ACCEPTED, REJECTED, SUPERSEDED, EXTERNAL }

/**
 * The filings the app builds, with the calendar obligation each one fulfils. Each is named with its
 * NAV form when its result has one ("VAT return (form 2665)", "… (form 26HIPAK)"), as the calendar does.
 */
enum class FilingKind(
    val obligation: ObligationKind,
) {
    VAT_RETURN(ObligationKind.VAT_RETURN),
    CONTRIBUTIONS_2658(ObligationKind.CONTRIBUTIONS_RETURN),
    HIPA(ObligationKind.LOCAL_BUSINESS_TAX_RETURN),
}

/**
 * One transfer: amount, collection account and the közlemény (the owner's adóazonosító jel).
 * [taxType] lets a bank debit be matched to it (core NavPaymentMatcher); null only on versions
 * stored before it existed, which are then marked paid by hand.
 */
data class Payment(
    val label: Text,
    val account: String,
    val amountHuf: BigDecimal,
    val reference: String?,
    val taxType: TaxType? = null,
)

data class Filing(
    val id: FilingId,
    val kind: FilingKind,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val version: Int,
    val state: FilingState,
    /** False when the law requires no return for the period (e.g. an AAM month with no reverse charge). */
    val required: Boolean,
    val result: Map<String, Any?>,
    val inputsHash: String,
    val resultHash: String,
    val issues: List<Issue>,
    val provisionalInputs: List<String>,
    val deadline: LocalDate?,
    val payableHuf: Money?,
    /** The transfers to make, as filed: part of the stored result, so plain forint numbers like [result]. */
    val payments: List<Payment>,
    val revisesFilingId: FilingId?,
    val approvedAt: OffsetDateTime?,
    val approvedVia: String?,
    val approvedBy: String?,
    val submittedAt: OffsetDateTime?,
    /** NAV's érkeztetési szám, entered when the return was submitted by hand. */
    val submissionRef: String?,
    /** The receipt PDF the owner attached when marking it submitted. */
    val receiptDocumentId: DocumentId?,
    val paidAt: OffsetDateTime?,
    val paidHuf: Money?,
    /** The invoices this version was computed from. */
    val inputInvoiceIds: List<InvoiceId>,
    val createdAt: OffsetDateTime,
    val updatedAt: OffsetDateTime,
    @field:Schema(description = "The ETag of this row, raised by every change to it; not the return's version number.")
    val rowVersion: Int,
) {
    /** For logs and audit; owner-facing texts use [labelParams] with a catalog entry. */
    val label: String get() = "$kind $periodStart – $periodEnd"

    /**
     * The parameters every filing text names the filing by: `{kind@filing.kind} {periodStart} – {periodEnd}`,
     * then [more] of the text's own.
     */
    fun labelParams(vararg more: Pair<String, Any?>): List<Pair<String, Any?>> =
        listOf("kind" to name(kind, formCode()), "periodStart" to periodStart, "periodEnd" to periodEnd) + more

    /** The NAV form the result was computed for: the rule book's code for the period's year (FilingCalculator). */
    fun formCode(): String? = result["form"] as? String

    companion object {
        /**
         * `{kind@filing.kind}` of a filing: the kind, named with its [form] when it has one.
         * The code is year-specific, so without one the name has no number rather than a guessed one.
         */
        fun name(
            kind: FilingKind,
            form: String?,
        ): Any = form?.let { Catalog.text("filing.named", "kind" to kind, "form" to it) } ?: kind
    }
}

/** What one computation produced, before it is compared with the stored versions. */
data class ComputedFiling(
    val kind: FilingKind,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    val required: Boolean,
    val result: Map<String, Any?>,
    val inputsHash: String,
    val resultHash: String,
    val issues: List<Issue>,
    val provisionalInputs: List<String>,
    val deadline: LocalDate?,
    val payableHuf: BigDecimal?,
    val payments: List<Payment>,
    /** The invoices the result was computed from. */
    val inputInvoiceIds: List<InvoiceId> = emptyList(),
) {
    val blocked: Boolean get() = issues.any { it.blocking }
}
