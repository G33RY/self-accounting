package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.inbox.api.AlertDraft
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.isolatingFailure
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.StartupJob
import hu.gergoimre.selfaccounting.core.Text
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Repairs the invoices read from a document whose NAV report came before NAV's lines replaced the
 * reading's ([NavLines]): each gets NAV's lines from its stored NAV XML. An invoice repaired holds NAV's
 * lines and is no longer selected, so a repeat run changes nothing. An invoice whose XML is gone or
 * unreadable keeps its lines and is named in one alert, which follows: it closes once none is left.
 */
@Component
class NavLinesRepair(
    private val repo: Invoices,
    private val candidates: NavLinesRepairRepository,
    private val reports: StoredNavReports,
    private val navLines: NavLines,
    private val remaps: NavRemapRepository,
    private val alerts: AlertService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** One run: how many invoices it looked at and how many got NAV's lines. */
    class Run(
        val attempted: Int,
        val repaired: Int,
    )

    fun run(): Run {
        var after: InvoiceId? = null
        var attempted = 0
        var repaired = 0
        val unrepaired = mutableListOf<Text>()
        var batches = 0
        while (batches++ < MAX_BATCHES) {
            val batch = candidates.candidates(after, BATCH)
            batch.forEach { id ->
                attempted++
                when (val outcome = attempt(id)) {
                    null -> repaired++
                    else -> unrepaired += outcome
                }
            }
            if (batch.size < BATCH) break
            after = batch.last()
        }
        alerts.follow(TOPIC, unrepaired.takeIf { it.isNotEmpty() }?.let(::alert))
        return Run(attempted, repaired)
    }

    /** Gives [id] NAV's lines; null when done, else what the owner is told about it. A failure never stops the run. */
    private fun attempt(id: InvoiceId): Text? {
        val invoice = repo.existing(id)
        val number = invoice.invoiceNumber ?: "–"
        return isolatingFailure { repair(invoice) }.getOrElse { e ->
            log.warn("Giving invoice {} NAV's lines from its stored NAV XML failed", id, e)
            Catalog.text("alert.$CODE.failed", "number" to number)
        }
    }

    private fun repair(invoice: Invoice): Text? {
        val report = reports.of(invoice) ?: return Catalog.text("alert.$CODE.xmlMissing", "number" to (invoice.invoiceNumber ?: "–"))
        val nav = StoredNavReports.lines(report)
        val navValue = InvoiceFields.string(nav)
        // NAV's values follow the XML as it is read today, as the NAV remap does.
        if (invoice.navValues?.get(InvoiceFields.LINES) != navValue) remaps.rewriteNavLines(invoice.id, navValue)
        navLines.takeOver(invoice, nav, Actor.SYSTEM)
        return null
    }

    private fun alert(unrepaired: List<Text>) =
        AlertDraft(
            code = CODE,
            severity = Severity.WARNING,
            text = Catalog.text("alert.$CODE", "count" to unrepaired.size),
            dedupeKey = TOPIC,
            details = unrepaired,
        )

    companion object {
        const val JOB = "nav-lines-repair"
        const val CODE = "NAV_LINES_REPAIR"
        const val TOPIC = CODE
        const val BATCH = 100

        /** A cap on one run: far above the invoices a sole trader has, so it ends even if the selection misbehaves. */
        const val MAX_BATCHES = 50
        val JOB_TIMEOUT: Duration = Duration.ofMinutes(10)
    }
}

@Configuration
class NavLinesRepairJobs {
    /** Gives the invoices merged with NAV before NAV's lines replaced the reading's NAV's lines, at each start. */
    @Bean
    fun navLinesRepairJob(repair: NavLinesRepair) =
        StartupJob(NavLinesRepair.JOB, NavLinesRepair.JOB_TIMEOUT) {
            val run = repair.run()
            if (run.attempted == 0) {
                JobOutcome.Idle
            } else {
                JobOutcome.Done(Catalog.text("job.result.navLinesRepair", "attempted" to run.attempted, "repaired" to run.repaired))
            }
        }
}
