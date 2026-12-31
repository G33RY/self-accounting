package hu.gergoimre.selfaccounting.app.invoice.api

import com.fasterxml.jackson.annotation.JsonFormat
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.IncomingFile
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.invoice.internal.DocumentInvoiceDrafts
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceAssetMarks
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceClassifier
import hu.gergoimre.selfaccounting.app.invoice.internal.NavInvoiceImports
import hu.gergoimre.selfaccounting.app.invoice.internal.OwnerInvoiceChanges
import hu.gergoimre.selfaccounting.app.invoice.internal.existing
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.BillingKind
import hu.gergoimre.selfaccounting.core.classify.SupplyDate
import hu.gergoimre.selfaccounting.core.classify.SupplyDateGap
import hu.gergoimre.selfaccounting.core.classify.SupplyKind
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

data class LinePatch(
    val description: String? = null,
    val vatRate: BigDecimal? = null,
    /** In the invoice's currency, as exact decimal text (D11). */
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val netAmount: BigDecimal? = null,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val vatAmount: BigDecimal? = null,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val grossAmount: BigDecimal? = null,
    /** HUF amounts as printed on the invoice; when given they are used instead of a conversion. */
    val netHuf: Money? = null,
    val vatHuf: Money? = null,
    val vatTreatment: VatTreatment? = null,
    val deductibleShare: BigDecimal? = null,
    val taxPoint: LocalDate? = null,
    val vatExemptionCase: String? = null,
    val vatOutOfScopeCase: String? = null,
    val domesticReverseCharge: Boolean? = null,
    val supplyKind: SupplyKind? = null,
    val advance: Boolean? = null,
    /** On a purchase line: the asset it bought or upgraded. Send back what the invoice shows; a new link is made in the asset library. */
    val assetId: UUID? = null,
    /** On a sale line: the asset it sells. */
    val soldAssetId: UUID? = null,
    /** On a goods purchase line: the owner says it is no asset. */
    val notAsset: Boolean? = null,
)

/** A null field leaves the stored value unchanged; [lines], when given, replaces all lines. */
data class InvoicePatch(
    val direction: InvoiceDirection? = null,
    val invoiceNumber: String? = null,
    val supplierName: String? = null,
    val supplierTaxNumber: String? = null,
    val supplierEuVatNumber: String? = null,
    val supplierCountry: String? = null,
    val customerName: String? = null,
    val customerTaxNumber: String? = null,
    val customerEuVatNumber: String? = null,
    val customerCountry: String? = null,
    val issueDate: LocalDate? = null,
    val deliveryDate: LocalDate? = null,
    val paymentDueDate: LocalDate? = null,
    val currency: String? = null,
    /** In [currency] (the patched one, else the stored one), as exact decimal text (D11). */
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val netAmount: BigDecimal? = null,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val vatAmount: BigDecimal? = null,
    @field:JsonFormat(shape = JsonFormat.Shape.STRING) val grossAmount: BigDecimal? = null,
    /** HUF per one unit of [currency], with its date and source (e.g. MNB), as the owner chose it. */
    val fxRate: BigDecimal? = null,
    val fxRateDate: LocalDate? = null,
    val fxRateSource: String? = null,
    val goodsOrServices: GoodsOrServices? = null,
    val reverseChargeText: String? = null,
    val billingKind: BillingKind? = null,
    val billingPeriodStart: LocalDate? = null,
    val billingPeriodEnd: LocalDate? = null,
    val paidDate: LocalDate? = null,
    @field:Schema(description = "NEEDS_REVIEW or CANCELLED; confirming goes through POST /api/v1/invoices/{id}/confirm")
    val status: InvoiceStatus? = null,
    val lines: List<LinePatch>? = null,
    @field:Schema(description = "Why; required when a value NAV reported is changed")
    val reason: String? = null,
    @field:Schema(description = "The partner the invoice is with; left out, the link stays as it is")
    val partner: PartnerChoice? = null,
)

/** The owner's choice of an invoice's partner. */
data class PartnerChoice(
    @field:Schema(description = "The partner chosen; null hands the link back to the automatic resolution")
    val partnerId: UUID?,
    @field:Schema(description = "Why; required when the tax number printed on the invoice is another partner's")
    val reason: String? = null,
)

/** An invoice after a change, with what the change did to the returns computed from it. */
data class InvoiceUpdate(
    val invoice: Invoice,
    val filingImpact: List<FilingImpact>,
)

enum class ImportOutcome { CREATED, EXISTING }

@Schema(description = "The invoice after a re-extraction was accepted, with the fields taken and those left as they were")
data class AppliedReading(
    val invoice: Invoice,
    val taken: List<String>,
    val skipped: List<String>,
    val filingImpact: List<FilingImpact>,
)

@Service
class InvoiceService(
    private val repo: Invoices,
    private val ownerNumbers: OwnerNumbers,
    private val classifier: InvoiceClassifier,
    private val drafts: DocumentInvoiceDrafts,
    private val navImports: NavInvoiceImports,
    private val changes: OwnerInvoiceChanges,
    private val core: CoreInvoices,
    private val assetMarks: InvoiceAssetMarks,
) {
    fun get(id: InvoiceId): Invoice = repo.existing(id)

    fun countByVerification(verification: Verification): Int = repo.countByVerification(verification)

    /**
     * Sales are invoices the owner issued: the supplier's törzsszám is the owner's own.
     * The owner issued it when one of the owner's numbers is printed on the seller's side.
     */
    fun directionFor(
        supplierTaxNumber: String?,
        supplierEuVatNumber: String?,
    ): InvoiceDirection =
        if (ownerNumbers.current().isOwn(supplierTaxNumber, supplierEuVatNumber)) InvoiceDirection.OUTBOUND else InvoiceDirection.INBOUND

    /**
     * Stores a draft read from a document. If the same invoice is already known (e.g. from NAV), the
     * document is linked to it instead and no second invoice is created.
     */
    fun createFromDocument(
        data: InvoiceData,
        actor: String,
    ): InvoiceId = drafts.fromDocument(data, actor)

    /** The owner starts an invoice by hand from its [file]: stored, not read, with an empty draft to fill in. */
    fun startByHand(
        file: IncomingFile,
        actor: String,
    ): ByHandDraft = drafts.byHand(file, actor)

    /** An empty draft for the owner to fill in by hand, with a question pointing at it. */
    fun createManualDraft(
        documentId: DocumentId,
        source: InvoiceSourceKind,
        reason: Text,
        actor: String,
    ): InvoiceId = drafts.manual(documentId, source, reason, actor)

    /**
     * Idempotent import from NAV. The raw XML is archived and the NAV transaction id kept. An invoice
     * already present from a PDF is merged by the dedupe key: an unconfirmed draft takes NAV's data
     * (the legally reported one), an owner-confirmed one keeps its data and is only compared.
     */
    fun importFromSource(
        source: SourceInvoice,
        actor: String,
    ): ImportOutcome = navImports.import(source, actor)

    /**
     * The owner's correction. Every changed field becomes OWNER-sourced and the audit keeps each
     * field's before and after. A value NAV reported can be corrected only with a reason, and then
     * the issuer should issue a modifying invoice (a WARNING says so); NAV's original stays visible.
     */
    fun patch(
        id: InvoiceId,
        patch: InvoicePatch,
        actor: String,
        ifMatch: IfMatch,
    ): InvoiceUpdate = changes.patch(id, patch, actor, ifMatch)

    /** Sets one line's asset mark (the asset a sale line sells, or "not an asset"), changing nothing else on the invoice. */
    fun markAsset(
        id: InvoiceId,
        lineNo: Int,
        mark: InvoiceLineAssetMark,
        actor: String,
        ifMatch: IfMatch,
    ): InvoiceUpdate = assetMarks.mark(id, lineNo, mark, actor, ifMatch)

    /**
     * The owner confirms the invoice's data. Refused while a BLOCKING check fails, unless
     * [overrideReason] says why it is right anyway (audited with the overridden checks). Claude's
     * reading becomes OWNER_VERIFIED; NAV's and the owner's own entries keep their verification.
     * [ifMatch] is the version the owner saw; null where none is named (the Telegram button).
     */
    fun confirm(
        id: InvoiceId,
        overrideReason: String?,
        via: String,
        actor: String,
        ifMatch: IfMatch?,
    ): InvoiceUpdate = changes.confirm(id, overrideReason, via, actor, ifMatch)

    /**
     * Takes a new reading's values (a re-extraction the owner accepted): [fields] when given, else
     * every differing field except those the owner typed or NAV reported, which are never
     * overwritten without being named. A NAV value is never replaced from a reading at all: it is
     * corrected with a patch and a reason. The taken fields become CLAUDE-sourced; the invoice stays
     * unverified until it is confirmed. [ifMatch] is null for a background reading (the billing
     * backfill), which is written only while the invoice is at the version it read.
     */
    fun applyReading(
        id: InvoiceId,
        reading: InvoiceData,
        fields: List<String>?,
        proposalId: InvoiceProposalId,
        actor: String,
        ifMatch: IfMatch?,
    ): AppliedReading = changes.applyReading(id, reading, fields, proposalId, actor, ifMatch)

    /**
     * Runs core's classifier with the owner's supplier decisions, unless the owner set the lines by
     * hand. A case the rules cannot decide is asked once per partner, the suggestion first.
     */
    fun classify(id: InvoiceId) = classifier.classify(id)

    /** Reclassifies every invoice not confirmed by hand, e.g. after a supplier decision. */
    fun reclassifyOpen(): Int = classifier.reclassifyOpen()

    fun countToCheck(): Int = repo.countToCheck()

    /**
     * Purchases with a document whose supply date waits for something the document may print (core's
     * [SupplyDateGap.readable]: what it bills, the period, a due date, a payment day or a supply day),
     * for the billing backfill to read again.
     */
    fun awaitingReading(): List<InvoiceId> =
        repo
            .purchasesWithDocument()
            .filter { (core.supplyDate(it) as? SupplyDate.Undetermined)?.gap?.readable == true }
            .map { it.id }

    /**
     * Purchases with a document that wait for their billed period while neither the invoice nor its
     * lines have one: what a reading from before line periods were read left of an invoice whose lines
     * bill different periods. Only Claude's readings: an invoice the owner confirmed, typed in or
     * changed any field of is theirs, and is never read again for this.
     */
    fun awaitingLinePeriods(): List<InvoiceId> =
        repo
            .purchasesWithDocument()
            .filter { invoice ->
                invoice.verification == Verification.AI_UNVERIFIED &&
                    FieldSource.OWNER !in invoice.fieldSources.values &&
                    invoice.billingPeriodStart == null &&
                    invoice.billingPeriodEnd == null &&
                    invoice.linePeriods.isEmpty() &&
                    (core.supplyDate(invoice) as? SupplyDate.Undetermined)?.gap == SupplyDateGap.PERIOD
            }.map { it.id }

    /**
     * Purchases with a document whose lines are still the AI's reading, with no NAV data to take lines
     * from: what a reading from before items were read one by one may have folded together. Lines the
     * owner typed or classified by hand are theirs and are never read again for this.
     */
    fun awaitingItemLines(): List<InvoiceId> =
        repo
            .purchasesWithDocument()
            .filter { invoice ->
                invoice.navValues == null &&
                    invoice.fieldSources[InvoiceFields.LINES] == FieldSource.CLAUDE &&
                    invoice.classificationStatus != ClassificationStatus.CONFIRMED
            }.map { it.id }

    /**
     * Invoices not cancelled whose supply date cannot be determined, oldest issue first, each with
     * core's issue saying what it waits for (naming the invoice, for a link to it).
     */
    fun supplyDateWaits(): List<SupplyDateWait> =
        repo
            .active(InvoiceDirection.INBOUND)
            .mapNotNull { invoice ->
                val waiting = core.supplyDate(invoice) as? SupplyDate.Undetermined ?: return@mapNotNull null
                SupplyDateWait(invoice.id, invoice.issueDate, waiting.issue.forInvoice(invoice.id).asText())
            }.sortedWith(compareBy<SupplyDateWait, LocalDate?>(nullsLast()) { it.issueDate }.thenBy { it.invoiceId.value })

    /** The answer is stored for the partner (supplier memory), then every open invoice is reclassified. */
    @ApplicationModuleListener
    fun onAnswer(event: QuestionAnswered) = classifier.onAnswer(event)
}

/** An invoice whose supply date cannot be determined, and core's issue saying what it waits for. */
data class SupplyDateWait(
    val invoiceId: InvoiceId,
    val issueDate: LocalDate?,
    val what: Text,
)

/** The draft the owner fills in by hand, and the document it was made from. */
data class ByHandDraft(
    val invoiceId: InvoiceId,
    val documentId: DocumentId,
)
