package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceChainRepository
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceLineRepository
import hu.gergoimre.selfaccounting.app.invoice.internal.InvoiceRepository
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.OffsetDateTime

/** Where a page of the invoice list ended: the last row's issue date (null in the undated tail) and id. */
data class InvoiceListPosition(
    val issueDate: LocalDate?,
    val id: InvoiceId,
)

/** The stored invoices, for the modules that read or write them; the queries are [InvoiceRepository]'s. */
@Component
class Invoices(
    private val repository: InvoiceRepository,
    private val lines: InvoiceLineRepository,
    private val chains: InvoiceChainRepository,
) {
    /** Invoices of [direction] numbered one of [numbers] or naming one as their original ([InvoiceKeys.normalisedNumber] form). */
    fun chainCandidates(
        direction: InvoiceDirection,
        numbers: Collection<String>,
    ): List<Invoice> = chains.chainCandidates(direction, numbers)

    /** The stornos of [direction] not cancelled, at most [limit]. */
    fun stornos(
        direction: InvoiceDirection,
        limit: Int,
    ): List<InvoiceId> = chains.stornos(direction, limit)

    /** Inserts as [id] unless an invoice with the same dedupe key exists; returns the id or null. */
    fun insert(
        id: InvoiceId,
        data: InvoiceData,
        dedupeKey: String?,
        status: InvoiceStatus,
    ): InvoiceId? {
        val inserted = repository.insert(id, data, dedupeKey, status) ?: return null
        lines.replace(inserted, data.lines)
        return inserted
    }

    fun findIdByDedupeKey(key: String): InvoiceId? = repository.findIdByDedupeKey(key)

    fun find(id: InvoiceId): Invoice? = repository.find(id)

    /**
     * [find] for a background write that saves the whole invoice from what it read (sorting, forint
     * amounts): in the caller's transaction, the row stays locked until it ends, so two such writes
     * running side by side take turns instead of one saving over the other with what it read before.
     */
    fun lock(id: InvoiceId): Invoice? = repository.find(id, lock = true)

    /** Up to [limit] invoices after [after], newest issue date first, undated drafts last. */
    fun page(
        filter: InvoiceFilter,
        excluded: Set<InvoiceId>,
        after: InvoiceListPosition?,
        limit: Int,
    ): List<Invoice> = repository.page(filter, excluded, after, limit)

    /** Invoices whose lines may fall in [from]..[to] by tax point (lines can carry their own tax point). */
    fun forVatPeriod(
        from: LocalDate,
        to: LocalDate,
    ): List<Invoice> = repository.forVatPeriod(from, to)

    fun countByVerification(verification: Verification): Int = repository.countByVerification(verification)

    /** AI_UNVERIFIED invoices created before [before], oldest first. */
    fun unverifiedSince(before: OffsetDateTime): List<Invoice> = repository.unverifiedSince(before)

    /** Invoices not cancelled whose VAT treatment waits for the owner's decision, with their issue date. */
    fun undecidedTreatment(): List<Pair<InvoiceId, LocalDate?>> = repository.undecidedTreatment()

    /** Invoices the owner has to look at, each once: AI-read and unconfirmed, or needing review. */
    fun countToCheck(): Int = repository.countToCheck()

    /**
     * Writes every editable field of [invoice] back, and its lines when [withLines] (they belong to the
     * invoice). The version grows when anything changed. Inside the caller's transaction.
     */
    fun save(
        invoice: Invoice,
        withLines: Boolean,
    ) {
        val linesChanged = withLines && lines.of(invoice.id) != invoice.lines
        repository.save(invoice, changed = linesChanged)
        if (linesChanged) lines.replace(invoice.id, invoice.lines)
    }

    /**
     * [save] for a write based on [Invoice.version]: it happens only while the invoice is still at that
     * version, and always grows it. When another write came first, nothing is written: a 409
     * ([IfMatch.lostRace]).
     */
    fun saveAt(
        invoice: Invoice,
        withLines: Boolean,
    ) {
        if (!repository.saveAt(invoice)) IfMatch.lostRace(invoice.version)
        if (withLines) lines.replace(invoice.id, invoice.lines)
    }

    /** Sets the raw extraction (the Claude JSON as received) once; a later reading never replaces it. */
    fun setExtractionOnce(
        id: InvoiceId,
        extractionJson: String,
    ) = repository.setExtractionOnce(id, extractionJson)

    /** Every invoice of [direction] that is not cancelled, for payment matching. */
    fun active(direction: InvoiceDirection): List<Invoice> = repository.active(direction)

    /** Invoices by id, with lines. */
    fun findAll(ids: Collection<InvoiceId>): List<Invoice> = repository.findAll(ids)

    /** Every sale line the owner linked to the purchase of the asset it sells. */
    fun assetSales(): List<AssetSale> = lines.assetSales()

    /** The invoices with a line the owner marked as a capital asset. */
    fun withCapitalAssets(): List<Invoice> = repository.findAll(lines.withCapitalAssets())

    /** Purchases with a document, not cancelled. */
    fun purchasesWithDocument(): List<Invoice> = repository.purchasesWithDocument()

    /** Invoices whose classification is not final, to reclassify after a supplier decision. */
    fun unconfirmedClassification(): List<InvoiceId> = repository.unconfirmedClassification()
}
