package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionError
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Purchases the AI read before it read every item on its own, which may hold several items folded into
 * one line, and have no NAV data to take the lines from: each document is read once more for its items
 * ([ReExtractionService.fillItems]). It runs only when asked (POST /api/v1/jobs/item-lines-reread/run),
 * never by itself, since every reading is a paid call. Items that do not match the printed VAT summary
 * are not taken, and the owner is told on the invoice's alert.
 */
@Component
class ItemLinesReread(
    private val invoices: InvoiceService,
    private val reExtraction: ReExtractionService,
    private val extractor: InvoiceExtractor,
    private val alerts: AlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** One run: invoices read, those whose lines were taken, readings that failed (tried again), and those left for another run. */
    data class Run(
        val read: Int,
        val taken: Int,
        val failed: Int,
        val remaining: Int,
    )

    /** The invoices waiting for their items to be read, of a document Claude reads. */
    fun pending(): List<InvoiceId> {
        val waiting = invoices.awaitingItemLines()
        val read = reExtraction.readForItems(waiting)
        return waiting.filter { it !in read && reExtraction.canRead(it) }
    }

    /** Reads up to [BATCH] pending invoices; null when there is nothing to read or reading is not set up. */
    fun run(): Run? {
        if (!extractor.enabled) return null
        val pending = pending()
        if (pending.isEmpty()) return null
        var read = 0
        var taken = 0
        var failed = 0
        val batch = pending.take(BATCH)
        for (id in batch) {
            try {
                when (reExtraction.fillItems(id, Actor.SYSTEM)) {
                    ReExtractionService.ItemsReading.TAKEN -> {
                        taken++
                    }

                    ReExtractionService.ItemsReading.DISAGREES -> {
                        tell(id)
                    }

                    ReExtractionService.ItemsReading.UNCHANGED -> {
                        // The items read are the lines the invoice has.
                    }
                }
                read++
            } catch (e: AppException) {
                // A failed reading is tried again; any other refusal leaves the invoice as it is.
                if (e.errorType == ExtractionError.REEXTRACT_FAILED) failed++
                log.warn("Item re-read of invoice {}: {}", id, e.message)
            }
        }
        return Run(read, taken, failed, pending.size - batch.size)
    }

    private fun tell(id: InvoiceId) {
        alerts.raise(
            code = DISAGREES,
            severity = Severity.WARNING,
            text = Catalog.text("alert.$DISAGREES", "number" to (invoices.get(id).invoiceNumber ?: "–")),
            dedupeKey = "$DISAGREES:$id",
            subjectType = "invoice",
            subjectId = id,
        )
    }

    companion object {
        const val JOB = "item-lines-reread"
        const val DISAGREES = "ITEM_LINES_REREAD_DISAGREES"

        /** Readings per run, so a run stays within its timeout; the rest is requested again. */
        const val BATCH = 20
    }
}
