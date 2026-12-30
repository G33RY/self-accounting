package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.events.NavInvoicesRemapped
import hu.gergoimre.selfaccounting.app.platform.common.isolatingFailure
import hu.gergoimre.selfaccounting.app.platform.events.DomainEvents
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.StartupJob
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration

/**
 * Repairs invoices stored before NAV lines without line VAT took their share of the per-rate summary
 * VAT (NavInvoiceSource): each is read again from its stored NAV XML, once. A NAV-sourced invoice gets
 * its lines and NAV's values corrected, except a line whose VAT the owner changed; a document-sourced
 * one only NAV's values, so the NAV comparison stops showing a false difference. Every attempt is
 * recorded, so repeat runs change nothing; the returns are computed again once per batch.
 */
@Component
class NavInvoiceRemaps(
    private val repo: Invoices,
    private val remaps: NavRemapRepository,
    private val remapper: NavInvoiceRemapper,
    private val forints: InvoiceForints,
    private val classifier: InvoiceClassifier,
    private val alerts: AlertService,
    private val events: DomainEvents,
    private val tx: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** One batch: what it found, and whether more invoices wait. */
    class Run(
        val attempted: Int,
        val corrected: Int,
        val more: Boolean,
    )

    fun runBatch(): Run {
        val batch = remaps.candidates(BATCH)
        val attempts = batch.associateWith(::attempt)
        val corrected = attempts.filterValues { it.outcome == NavRemapOutcome.REMAPPED }.keys.toList()
        corrected.forEach { id ->
            forints.refresh(id)
            classifier.classify(id)
        }
        if (corrected.isNotEmpty()) {
            tx.executeWithoutResult { events.publish { stamp -> NavInvoicesRemapped(corrected, stamp.eventId, stamp.occurredAt) } }
        }
        val told = attempts.values.filter { it.details.isNotEmpty() }
        if (told.isNotEmpty()) {
            alerts.raise(
                code = ALERT,
                severity = Severity.INFO,
                text = Catalog.text("alert.$ALERT", "count" to told.size),
                // Every invoice is attempted once, so the batch's first one names this run's alert.
                dedupeKey = "$ALERT:${batch.first().value}",
                details = told.flatMap { it.details },
            )
        }
        return Run(batch.size, corrected.size, batch.size == BATCH)
    }

    /** Remaps [id] in its own transaction; a failure is recorded on the invoice and never stops the batch. */
    private fun attempt(id: InvoiceId): Attempt =
        isolatingFailure { checkNotNull(tx.execute { remapper.remap(repo.lockedExisting(id)) }) }.getOrElse { e ->
            log.warn("Remapping invoice {} from its NAV XML failed", id, e)
            val number = repo.find(id)?.invoiceNumber ?: "–"
            tx.executeWithoutResult { remaps.record(id, NavRemapOutcome.FAILED, e.message ?: e.javaClass.simpleName) }
            Attempt(NavRemapOutcome.FAILED, listOf(Catalog.text("alert.NAV_INVOICES_REMAPPED.failed", "number" to number)))
        }

    companion object {
        const val JOB = "nav-invoice-remap"
        const val ALERT = "NAV_INVOICES_REMAPPED"
        const val BATCH = 100
        val JOB_TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}

@Configuration
class NavInvoiceRemapJobs {
    /** Repairs the NAV invoices stored with line VAT 0, a batch per run; it asks for itself again while any remain. */
    @Bean
    fun navInvoiceRemapJob(
        remaps: NavInvoiceRemaps,
        requests: JobRequests,
    ) = StartupJob(NavInvoiceRemaps.JOB, NavInvoiceRemaps.JOB_TIMEOUT) {
        val run = remaps.runBatch()
        if (run.more) requests.request(NavInvoiceRemaps.JOB)
        if (run.attempted == 0) {
            JobOutcome.Idle
        } else {
            JobOutcome.Done(Catalog.text("job.result.navInvoiceRemap", "attempted" to run.attempted, "corrected" to run.corrected))
        }
    }
}
