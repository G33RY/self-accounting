package hu.gergoimre.selfaccounting.app.bank.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.LinkedBankPayment
import hu.gergoimre.selfaccounting.app.invoice.api.PaidInvoices
import hu.gergoimre.selfaccounting.app.invoice.events.InvoicePartnerChanged
import hu.gergoimre.selfaccounting.app.partner.api.LinkBackfill
import hu.gergoimre.selfaccounting.app.partner.api.PartnerBankFlow
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerPaymentFigures
import hu.gergoimre.selfaccounting.app.partner.api.PartnerReferences
import hu.gergoimre.selfaccounting.app.partner.events.PartnerDecisionsChanged
import hu.gergoimre.selfaccounting.app.partner.events.PartnersMerged
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.app.platform.jobs.StartupJob
import hu.gergoimre.selfaccounting.core.bank.BankFormat
import hu.gergoimre.selfaccounting.core.bank.RevolutCsv
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

/** The bank module's side of the partner and invoice ports: rows naming a partner, payments and flows. */
@Component
class BankPartnerFigures(
    private val links: BankPartnerRepository,
) : PartnerReferences,
    PartnerPaymentFigures,
    PaidInvoices {
    override fun count(partner: PartnerId): Int = links.countFor(partner)

    override fun paidOn(invoiceIds: Set<UUID>): Map<UUID, LocalDate> = links.paidOn(invoiceIds)

    override fun flows(
        partners: Set<PartnerId>,
        from: LocalDate,
        to: LocalDate,
    ): List<PartnerBankFlow> = links.flows(partners, from, to)

    override fun payments(invoices: Set<InvoiceId>): Map<InvoiceId, List<LinkedBankPayment>> = links.payments(invoices)
}

/**
 * Keeps bank rows' partner links in step: a merged partner's rows move to the partner it became part
 * of, a row paying an invoice follows the invoice's partner, and a changed decision sorts the open
 * rows again.
 */
@Component
class BankPartnerSync(
    private val links: BankPartnerRepository,
    private val partnerLinks: BankPartnerLinks,
    private val transactions: BankTransactionRepository,
    private val service: BankTransactionService,
    private val requests: JobRequests,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    @ApplicationModuleListener
    fun onMerged(event: PartnersMerged) {
        tx.executeWithoutResult { links.repoint(event.absorbedId, event.survivorId) }
        requests.request(RECLASSIFY_JOB, Catalog.text("partner.cause.merged"))
    }

    @ApplicationModuleListener
    fun onInvoicePartnerChanged(event: InvoicePartnerChanged) {
        service.relinkPayments(event.invoiceId)
    }

    @ApplicationModuleListener
    fun onDecisionsChanged(event: PartnerDecisionsChanged) {
        requests.request(RECLASSIFY_JOB, Catalog.text("partner.cause.decisions", "fields" to event.fields.joinToString()))
    }

    /**
     * Links up to [BATCH] rows never linked yet (those imported before partners), and names the
     * counterparty of rows imported before the reader read it (a card payment's merchant), linking
     * them again by it; true while more remain. The open rows are then sorted again, so a partner's
     * decisions apply to the rows newly linked to it.
     */
    fun backfill(): LinkBackfill {
        val unnamed = unnamed()
        val named = unnamed.take(BATCH)
        val namedIds = named.map { it.id }.toSet()
        val batch = named + transactions.findAll(links.unresolved(BATCH).filterNot { it in namedIds })
        val linked =
            checkNotNull(
                tx.execute {
                    named.forEach { links.nameCounterparty(it.id, checkNotNull(it.counterparty)) }
                    batch.count { partnerLinks.relink(it) != null }
                },
            ) { "the backfill transaction returned nothing" }
        if (batch.isNotEmpty()) {
            audit.record(Actor.SYSTEM, AuditAction.PARTNER_LINKS_BACKFILLED, details = mapOf("bankTransactions" to batch.size))
        }
        if (named.isNotEmpty()) requests.request(RECLASSIFY_JOB, Catalog.text("partner.cause.counterpartiesNamed"))
        return LinkBackfill(batch.size, linked, links.countUnresolved() > 0 || unnamed.size > named.size)
    }

    /** Rows stored without the counterparty their wording names, with it. */
    private fun unnamed(): List<StoredBankTransaction> =
        transactions.findAll(links.withoutCounterparty()).mapNotNull { row ->
            // Only Revolut's reader once left merchants unnamed; a BinX row has its partner from the export.
            row
                .takeIf { BankFormat.of(it.bank) == BankFormat.REVOLUT }
                ?.let { RevolutCsv.counterparty(it.type, it.description) }
                ?.let { row.copy(counterparty = it) }
        }

    companion object {
        const val BACKFILL_JOB = "bank-partner-backfill"
        const val RECLASSIFY_JOB = "bank-reclassify"
        val JOB_TIMEOUT: Duration = Duration.ofMinutes(5)
        const val BATCH = 500
    }
}

@Configuration
class BankPartnerJobs {
    /** Links the rows imported before partners existed, a batch per run; it asks for itself again while any remain. */
    @Bean
    fun bankPartnerBackfillJob(
        sync: BankPartnerSync,
        requests: JobRequests,
    ) = StartupJob(BankPartnerSync.BACKFILL_JOB, BankPartnerSync.JOB_TIMEOUT) {
        val run = sync.backfill()
        if (run.more) requests.request(BankPartnerSync.BACKFILL_JOB)
        run.outcome("job.result.bankPartnerLinks")
    }

    /** Sorts the open bank rows again after a partner's decisions changed or a merge. */
    @Bean
    fun bankReclassifyJob(service: BankTransactionService) =
        Job(BankPartnerSync.RECLASSIFY_JOB, Schedule.OnRequest, BankPartnerSync.JOB_TIMEOUT, RetryPolicy.NONE) {
            service.reclassifyOpen()
            JobOutcome.Done(Catalog.text("job.result.bankReclassified"))
        }
}
