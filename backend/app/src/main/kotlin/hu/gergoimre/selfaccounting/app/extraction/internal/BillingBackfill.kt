package hu.gergoimre.selfaccounting.app.extraction.internal

import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionError
import hu.gergoimre.selfaccounting.app.extraction.api.InvoiceExtractor
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceService
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.config.ServingOnly
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Foreign purchases whose supply date waits for something their document may print (core
 * SupplyDates; every return they may belong to is blocked) are read once more for it, once per
 * version of the reading ([ReExtractionService.BILLING_HINT]). Those still waiting for a period from
 * a reading before line periods were read, untouched by the owner, are read once for their lines'
 * periods ([ReExtractionService.LINE_PERIODS_HINT]). An invoice whose reading cannot tell, or whose
 * document Claude cannot read, is left to the owner, whom its page asks.
 */
@Component
class BillingBackfill(
    private val invoices: InvoiceService,
    private val reExtraction: ReExtractionService,
    private val extractor: InvoiceExtractor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** One run: invoices read, those that got fields, readings that failed (tried again), and those left for another run. */
    data class Run(
        val read: Int,
        val filled: Int,
        val failed: Int,
        val remaining: Int,
    )

    /** One invoice to read and the note it is read with, which also marks it as read. */
    data class Reading(
        val invoice: InvoiceId,
        val hint: String,
    )

    /** The invoices waiting for a reading they have not had yet, of a document Claude reads. */
    fun pending(): List<Reading> {
        val waiting = invoices.awaitingReading()
        val readForBilling = reExtraction.readForBilling(waiting)
        val billing = waiting.filter { it !in readForBilling && reExtraction.canRead(it) }
        val waitingForLines = invoices.awaitingLinePeriods().filter { it !in billing }
        val readForLines = reExtraction.readForLinePeriods(waitingForLines)
        val lines = waitingForLines.filter { it !in readForLines && reExtraction.canRead(it) }
        return billing.map { Reading(it, ReExtractionService.BILLING_HINT) } +
            lines.map { Reading(it, ReExtractionService.LINE_PERIODS_HINT) }
    }

    /** Reads up to [BATCH] pending invoices; null when there is nothing to read or reading is not set up. */
    fun run(): Run? {
        if (!extractor.enabled) return null
        val pending = pending()
        if (pending.isEmpty()) return null
        var read = 0
        var filled = 0
        var failed = 0
        val batch = pending.take(BATCH)
        for ((id, hint) in batch) {
            try {
                if (reExtraction.fillBilling(id, Actor.SYSTEM, hint).isNotEmpty()) filled++
                read++
            } catch (e: AppException) {
                // A failed reading is tried again; any other refusal leaves the invoice to the owner, whom its page asks.
                if (e.errorType == ExtractionError.REEXTRACT_FAILED) failed++
                log.warn("Billing backfill of invoice {}: {}", id, e.message)
            }
        }
        return Run(read, filled, failed, pending.size - batch.size)
    }

    companion object {
        const val JOB = "billing-backfill"

        /** Readings per run, so a run stays within its timeout; the rest is requested again. */
        const val BATCH = 20
    }
}

/** On start, invoices still waiting for a reading are read by the next tick (the start does not wait for Claude). */
@Component
@ServingOnly
class BillingBackfillStartup(
    private val backfill: BillingBackfill,
    private val requests: JobRequests,
) {
    @EventListener(ApplicationReadyEvent::class)
    fun onStart() {
        if (backfill.pending().isNotEmpty()) requests.request(BillingBackfill.JOB)
    }
}
