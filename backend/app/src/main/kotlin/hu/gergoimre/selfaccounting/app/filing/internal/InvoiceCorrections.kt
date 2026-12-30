package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.invoice.api.FilingImpact
import hu.gergoimre.selfaccounting.app.invoice.api.ImpactOutcome
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceImpactAssessor
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.isolatingFailure
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * A changed invoice recomputes the returns at once, so the owner sees the impact in the answer. A
 * draft or a version awaiting approval is replaced and its approval asked again; an approved or
 * submitted one gets a revising version and a CRITICAL alert naming the invoice. When that fails, no
 * impact is reported and a filings-refresh run is requested with the same cause, so the job's retry
 * policy takes over.
 */
@Component
class InvoiceCorrections(
    private val filings: FilingService,
    private val requests: JobRequests,
    private val invoices: Invoices,
) : InvoiceImpactAssessor {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun recompute(
        invoiceId: InvoiceId,
        actor: String,
    ): List<FilingImpact> {
        val invoice = invoices.find(invoiceId)
        val cause =
            Catalog.text(
                "filing.cause.invoiceChanged",
                "invoiceId" to invoiceId,
                "number" to (invoice?.invoiceNumber ?: "–"),
                "actor" to actor,
            )
        val done =
            isolatingFailure { filings.refreshAll(cause) }.getOrElse { e ->
                log.warn("Recomputing the returns after invoice {} failed; the filings-refresh job retries it", invoiceId, e)
                requests.request(FilingJobs.FILINGS_REFRESH, cause)
                return emptyList()
            }
        if (done.changes.isEmpty()) {
            return listOf(
                FilingImpact(ImpactOutcome.UNCHANGED, null, null, null, Catalog.text("filingImpact.unchanged")),
            )
        }
        return done.changes.map { c ->
            val label =
                Catalog.text(
                    "filing.label",
                    "kind" to Filing.name(c.kind, c.form),
                    "periodStart" to c.periodStart,
                    "periodEnd" to c.periodEnd,
                )
            if (c.selfRevision) {
                FilingImpact(
                    ImpactOutcome.SELF_REVISION_NEEDED,
                    c.filingId.value,
                    c.alertId,
                    label,
                    Catalog.text(
                        "filingImpact.selfRevision",
                        "version" to c.version,
                    ),
                )
            } else {
                FilingImpact(
                    ImpactOutcome.RECOMPUTED,
                    c.filingId.value,
                    null,
                    label,
                    Catalog.text(
                        "filingImpact.recomputed",
                        "version" to c.version,
                    ),
                )
            }
        }
    }
}
