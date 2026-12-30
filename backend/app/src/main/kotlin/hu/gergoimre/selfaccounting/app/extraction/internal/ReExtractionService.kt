package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.api.Document
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.DocumentService
import hu.gergoimre.selfaccounting.app.document.api.FileTypes
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractedInvoice
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionError
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.invoice.api.AppliedReading
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceProposalId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.ReadingIssues
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import java.time.OffsetDateTime

@Schema(description = "One field of a re-extraction proposal")
data class ProposedField(
    val field: String,
    val current: String?,
    val proposed: String?,
    @field:Schema(description = "Who set the current value") val source: FieldSource?,
    @field:Schema(
        description = "True when accepting the proposal in full leaves this field as it is (the owner typed it or NAV reported it)",
    ) val kept: Boolean,
)

@Schema(description = "A new reading of an invoice's document: the fields where it differs from the invoice")
data class InvoiceProposal(
    val id: InvoiceProposalId,
    val invoiceId: InvoiceId,
    val hint: String?,
    val changes: List<ProposedField>,
    val acceptedAt: OffsetDateTime?,
    val createdAt: OffsetDateTime,
)

/**
 * Reads an invoice's document again, optionally with the owner's hint, and keeps the result as a
 * proposal: nothing changes until the owner accepts it, in full or field by field.
 */
@Service
class ReExtractionService(
    private val proposals: InvoiceProposalRepository,
    private val json: Json,
    private val extractor: InvoiceExtractor,
    private val mapping: ExtractedInvoices,
    private val documents: DocumentService,
    private val invoices: InvoiceService,
    private val audit: AuditLog,
) {
    fun propose(
        invoiceId: InvoiceId,
        hint: String?,
        actor: String,
    ): InvoiceProposal {
        val documentId = documentOf(invoices.get(invoiceId))
        val document = documents.get(documentId)
        requireReadable(document)
        val note = hint?.trim()?.take(ClaudeInvoiceExtractor.MAX_HINT_CHARS)?.takeIf { it.isNotEmpty() }
        val reading = read(document, note)
        val values = InvoiceFields.values(mapping.toInvoiceData(documentId, InvoiceSourceKind.UPLOAD, reading))
        val id = proposals.insert(invoiceId, note, reading, values)
        audit.record(actor, AuditAction.INVOICE_REEXTRACT, "invoice", invoiceId, mapOf("proposalId" to id, "hint" to note))
        return get(invoiceId, id)
    }

    fun get(
        invoiceId: InvoiceId,
        proposalId: InvoiceProposalId,
    ): InvoiceProposal {
        val row = row(invoiceId, proposalId)
        val invoice = invoices.get(invoiceId)
        val current = InvoiceFields.values(invoice)
        val changes =
            InvoiceFields.NAMES.filter { current[it] != row.values[it] }.map {
                val source = invoice.fieldSources[it]
                ProposedField(it, current[it], row.values[it], source, kept = source == FieldSource.OWNER || source == FieldSource.NAV)
            }
        return InvoiceProposal(row.id, invoiceId, row.hint, changes, row.acceptedAt, row.createdAt)
    }

    /** [fields] null accepts the proposal in full (the owner's and NAV's values stay). Accepted once. */
    fun accept(
        invoiceId: InvoiceId,
        proposalId: InvoiceProposalId,
        fields: List<String>?,
        actor: String,
        ifMatch: IfMatch,
    ): AppliedReading {
        val row = row(invoiceId, proposalId)
        if (row.acceptedAt != null) throw ExtractionError.REEXTRACT_ALREADY_ACCEPTED.exception("id" to proposalId)
        if (fields != null && fields.isEmpty()) throw ExtractionError.REEXTRACT_NO_FIELDS.exception()
        val invoice = invoices.get(invoiceId)
        val reading = json.read(row.extraction, ExtractedInvoice::class.java)
        val data = mapping.toInvoiceData(documentOf(invoice), invoice.source, reading)
        val result = invoices.applyReading(invoiceId, data, fields, proposalId, actor, ifMatch)
        proposals.markAccepted(proposalId, actor)
        return result
    }

    /**
     * Reads [invoiceId]'s document again for what decides its supply date ([BILLING_HINT]) and takes
     * the [SUPPLY_FIELDS] nobody has set yet (a payment day from the bank gives way to one printed).
     * The invoice exists already, so a reading that takes the document for a receipt or a payment
     * confirmation still says what it bills. The reading stays as a proposal, which also marks the
     * invoice as read with this hint. Returns the fields taken; none when the reading cannot tell.
     */
    fun fillBilling(
        invoiceId: InvoiceId,
        actor: String,
        hint: String = BILLING_HINT,
    ): List<String> {
        val invoice = invoices.get(invoiceId)
        val documentId = documentOf(invoice)
        val document = documents.get(documentId)
        requireReadable(document)
        val reading =
            try {
                extractor.extract(documents.content(document.id).second, document.mimeType, hint)
            } catch (e: ExtractionException) {
                throw ExtractionError.REEXTRACT_FAILED.exception("reason" to e.message, cause = e)
            }
        val data = mapping.toInvoiceData(documentId, invoice.source, reading)
        val values = InvoiceFields.values(data)
        val id = proposals.insert(invoiceId, hint, reading, values)
        audit.record(actor, AuditAction.INVOICE_REEXTRACT, "invoice", invoiceId, mapOf("proposalId" to id, "hint" to hint))
        val fields = SUPPLY_FIELDS.filter { invoice.fieldSources[it] in OPEN_SOURCES && values[it] != null }
        if (fields.isEmpty()) return emptyList()
        invoices.applyReading(invoiceId, data, fields, id, actor, ifMatch = null)
        proposals.markAccepted(id, actor)
        return fields
    }

    /** What reading an invoice's items again did ([fillItems]). */
    enum class ItemsReading { TAKEN, UNCHANGED, DISAGREES }

    /**
     * Reads [invoiceId]'s document again item by item ([LINE_ITEMS_HINT]) while its lines are still the AI's
     * reading: the items become its lines, with the totals as read where the AI's reading of them stands,
     * when they match the printed VAT summary. Items that do not are not taken (DISAGREES): nothing is
     * guessed. The reading stays as a proposal, which also marks the invoice as read for its items.
     */
    fun fillItems(
        invoiceId: InvoiceId,
        actor: String,
    ): ItemsReading {
        val invoice = invoices.get(invoiceId)
        val documentId = documentOf(invoice)
        val document = documents.get(documentId)
        requireReadable(document)
        val reading =
            try {
                extractor.extract(documents.content(document.id).second, document.mimeType, LINE_ITEMS_HINT)
            } catch (e: ExtractionException) {
                throw ExtractionError.REEXTRACT_FAILED.exception("reason" to e.message, cause = e)
            }
        val data = mapping.toInvoiceData(documentId, invoice.source, reading)
        val values = InvoiceFields.values(data)
        val id = proposals.insert(invoiceId, LINE_ITEMS_HINT, reading, values)
        audit.record(actor, AuditAction.INVOICE_REEXTRACT, "invoice", invoiceId, mapOf("proposalId" to id, "hint" to LINE_ITEMS_HINT))
        if (ReadingIssues.of(data.sourceIssues).isNotEmpty()) return ItemsReading.DISAGREES
        val current = InvoiceFields.values(invoice)
        val fields =
            (listOf(InvoiceFields.LINES) + ITEM_TOTALS).filter {
                invoice.fieldSources[it] == FieldSource.CLAUDE && values[it] != null && values[it] != current[it]
            }
        if (InvoiceFields.LINES !in fields) return ItemsReading.UNCHANGED
        invoices.applyReading(invoiceId, data, fields, id, actor, ifMatch = null)
        proposals.markAccepted(id, actor)
        return ItemsReading.TAKEN
    }

    /** Of [ids], the invoices read for their items already ([LINE_ITEMS_HINT]), which are never read for them again. */
    fun readForItems(ids: Collection<InvoiceId>): Set<InvoiceId> = proposals.invoicesWithHint(ids, LINE_ITEMS_HINT)

    /** Of [ids], the invoices the billing backfill has read with the current [BILLING_HINT] already. */
    fun readForBilling(ids: Collection<InvoiceId>): Set<InvoiceId> = proposals.invoicesWithHint(ids, BILLING_HINT)

    /** Of [ids], the invoices read for their lines' periods already ([LINE_PERIODS_HINT]), which are never read for them again. */
    fun readForLinePeriods(ids: Collection<InvoiceId>): Set<InvoiceId> = proposals.invoicesWithHint(ids, LINE_PERIODS_HINT)

    /** True when [invoiceId] has a document of a type Claude reads. */
    fun canRead(invoiceId: InvoiceId): Boolean {
        val documentId = invoices.get(invoiceId).documentId ?: return false
        return FileTypes.isExtractable(documents.get(documentId).mimeType)
    }

    private fun documentOf(invoice: Invoice): DocumentId =
        invoice.documentId ?: throw ExtractionError.REEXTRACT_NO_DOCUMENT.exception("id" to invoice.id)

    /** Reading is set up and [document] is a type Claude reads. */
    private fun requireReadable(document: Document) {
        if (!extractor.enabled) throw ExtractionError.REEXTRACT_NOT_CONFIGURED.exception()
        if (!FileTypes.isExtractable(document.mimeType)) {
            throw ExtractionError.REEXTRACT_UNREADABLE_TYPE.exception("type" to document.mimeType)
        }
    }

    /** Claude's new reading of [document], with the owner's [note]; refused when it fails or is no invoice. */
    private fun read(
        document: Document,
        note: String?,
    ): ExtractedInvoice {
        val reading =
            try {
                extractor.extract(documents.content(document.id).second, document.mimeType, note)
            } catch (e: ExtractionException) {
                throw ExtractionError.REEXTRACT_FAILED.exception("reason" to e.message, cause = e)
            }
        if (!reading.isInvoice) throw ExtractionError.REEXTRACT_NOT_INVOICE.exception("kind" to reading.documentKind)
        return reading
    }

    companion object {
        /**
         * The note the billing backfill reads with. Its proposals are found by this text, so changing it
         * reads every invoice still waiting once more, and once only: change it whenever the reading
         * of these fields improves (the prompt, the schema or this note).
         */
        const val BILLING_HINT =
            "Read what this invoice bills (one supply, a service period or a prepayment); the service period's first and " +
                "last day, also when it is printed only on the line items or as a month; the payment due date; the supply " +
                "date; and the day it was paid if stated."

        /**
         * The note an invoice waiting for its period is read with once for its lines' periods (BillingBackfill),
         * found by this text like [BILLING_HINT]. Never change it: that would read those invoices again.
         */
        const val LINE_PERIODS_HINT =
            "Read the period each line item bills (its first and last day as printed on the line), with the line's " +
                "description and amount; also what this invoice bills, the service period, the payment due date, the supply " +
                "date, and the day it was paid if stated."

        /**
         * The note an invoice is read with once for its items (ItemLinesReread), found by this text like
         * [BILLING_HINT]. Never change it: that would read those invoices again.
         */
        const val LINE_ITEMS_HINT =
            "Read every line item of this invoice as its own line, with its description, VAT rate, net, VAT and gross as " +
                "printed, and copy the VAT summary as printed."

        /** The totals an item reading may correct, with the lines, while they are the AI's. */
        private val ITEM_TOTALS = listOf("netAmount", "vatAmount", "grossAmount")

        /** What decides a foreign supplier's supply date (core SupplyDates), as the document may print it. */
        val SUPPLY_FIELDS =
            listOf(
                "billingKind",
                "billingPeriodStart",
                "billingPeriodEnd",
                InvoiceFields.LINE_PERIODS,
                "paidDate",
                "paymentDueDate",
                "deliveryDate",
            )

        /** A field nobody has set, or a payment day the bank gave, which a printed one replaces. */
        private val OPEN_SOURCES = setOf(null, FieldSource.BANK)
    }

    private fun row(
        invoiceId: InvoiceId,
        proposalId: InvoiceProposalId,
    ): StoredProposal = proposals.find(invoiceId, proposalId) ?: throw ExtractionError.REEXTRACT_NOT_FOUND.exception("id" to proposalId)
}
