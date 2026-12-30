package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.partner.api.LinkBackfill
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.partner.api.PartnerInvoiceFacts
import hu.gergoimre.selfaccounting.app.partner.api.PartnerInvoiceFigures
import hu.gergoimre.selfaccounting.app.partner.api.PartnerInvoiceOverview
import hu.gergoimre.selfaccounting.app.partner.api.PartnerLineFacts
import hu.gergoimre.selfaccounting.app.partner.api.PartnerReferences
import hu.gergoimre.selfaccounting.app.partner.api.TradeDirection
import hu.gergoimre.selfaccounting.app.partner.events.PartnerDecisionsChanged
import hu.gergoimre.selfaccounting.app.partner.events.PartnerSplitOff
import hu.gergoimre.selfaccounting.app.partner.events.PartnersMerged
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.app.platform.jobs.StartupJob
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChange
import hu.gergoimre.selfaccounting.app.settings.events.SettingsChanged
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDate

/** The invoice module's side of the partner ports: how many invoices name a partner, and their figures. */
@Component
class InvoicePartnerFigures(
    private val links: InvoicePartnerRepository,
    private val repo: Invoices,
) : PartnerReferences,
    PartnerInvoiceFigures {
    override fun count(partner: PartnerId): Int = links.countFor(partner)

    override fun invoices(
        partners: Set<PartnerId>,
        from: LocalDate,
        to: LocalDate,
    ): List<PartnerInvoiceFacts> = repo.findAll(links.idsOf(partners, from, to)).mapNotNull(::facts)

    override fun totalNet(
        direction: TradeDirection,
        from: LocalDate,
        to: LocalDate,
    ): Money? = links.totalNet(direction.invoiceDirection, from, to)

    override fun overview(partners: Set<PartnerId>): Map<PartnerId, PartnerInvoiceOverview> =
        links.overview(partners).mapValues { (_, o) ->
            PartnerInvoiceOverview(o.first.map { it.tradeDirection }.toSet(), o.second, o.third)
        }

    override fun partnersTrading(direction: TradeDirection): Set<PartnerId> = links.partnersTrading(direction.invoiceDirection)

    private fun facts(invoice: Invoice): PartnerInvoiceFacts? {
        val partner = invoice.partnerLink?.partnerId ?: return null
        val issued = invoice.issueDate ?: return null
        return PartnerInvoiceFacts(
            id = invoice.id.value,
            partnerId = partner,
            direction = invoice.direction.tradeDirection,
            issueDate = issued,
            dueDate = invoice.paymentDueDate,
            gross = invoice.currency?.let(CurrencyCode::ofOrNull)?.let { c -> invoice.grossAmount?.let { Money(it, c) } },
            netHuf = invoice.netHuf,
            vatHuf = invoice.vatHuf,
            grossHuf = invoice.grossHuf,
            lines = invoice.lines.map { PartnerLineFacts(it.vatTreatment, it.netHuf, it.vatHuf, it.deductibleShare) },
            unverified = invoice.verification == Verification.AI_UNVERIFIED,
            needsReview = invoice.status == InvoiceStatus.NEEDS_REVIEW,
        )
    }

    private val TradeDirection.invoiceDirection
        get() = if (this == TradeDirection.PURCHASE) InvoiceDirection.INBOUND else InvoiceDirection.OUTBOUND

    private val InvoiceDirection.tradeDirection
        get() = if (this == InvoiceDirection.INBOUND) TradeDirection.PURCHASE else TradeDirection.SALE
}

/**
 * Keeps invoices' partner links in step with the partners: a merge moves them, a split-off moves
 * the invoices the owner named, and a changed decision sorts the open invoices again.
 */
@Component
class InvoicePartnerSync(
    private val links: InvoicePartnerLinks,
    private val stored: InvoicePartnerRepository,
    private val classifier: InvoiceClassifier,
    private val requests: JobRequests,
    private val audit: AuditLog,
) {
    @ApplicationModuleListener
    fun onMerged(event: PartnersMerged) {
        links.repoint(event.absorbedId, event.survivorId)
        requests.request(RECLASSIFY_JOB, Catalog.text("partner.cause.merged"))
    }

    @ApplicationModuleListener
    fun onSplitOff(event: PartnerSplitOff) {
        links.splitOff(event.sourceId, event.createdId, event.invoiceIds.map(::InvoiceId), event.actor)
        requests.request(RECLASSIFY_JOB, Catalog.text("partner.cause.splitOff"))
    }

    @ApplicationModuleListener
    fun onDecisionsChanged(event: PartnerDecisionsChanged) {
        requests.request(RECLASSIFY_JOB, Catalog.text("partner.cause.decisions", "fields" to event.fields.joinToString()))
        // A moved supply date can move the 80. § rate day (or settle it), so the stored forints follow.
        if (event.movesSupplyDates()) requests.request(InvoiceForints.JOB, Catalog.text("partner.cause.dueOnIssue"))
    }

    /** The owner's tax number decides which invoices are theirs, so the open ones are sorted again with it. */
    @ApplicationModuleListener
    fun on(event: SettingsChanged) {
        if (event.change == SettingsChange.OWN_TAX_NUMBER) requests.request(RECLASSIFY_JOB, Catalog.text("settings.cause.ownTaxNumber"))
    }

    /** Links up to [BATCH] invoices never linked yet (those stored before partners). */
    fun backfill(): LinkBackfill {
        val batch = stored.unresolved(BATCH)
        val linked = batch.count { links.resolve(it) != null }
        if (batch.isNotEmpty()) {
            audit.record(Actor.SYSTEM, AuditAction.PARTNER_LINKS_BACKFILLED, details = mapOf("invoices" to batch.size))
        }
        return LinkBackfill(batch.size, linked, stored.countUnresolved() > 0)
    }

    fun reclassify(): Int = classifier.reclassifyOpen()

    companion object {
        const val BACKFILL_JOB = "partner-link-backfill"
        const val RECLASSIFY_JOB = "invoices-reclassify"
        val JOB_TIMEOUT: Duration = Duration.ofMinutes(5)
        const val BATCH = 200
    }
}

@Configuration
class InvoicePartnerJobs {
    /** Links the invoices stored before partners existed, a batch per run; it asks for itself again while any remain. */
    @Bean
    fun partnerLinkBackfillJob(
        sync: InvoicePartnerSync,
        requests: JobRequests,
    ) = StartupJob(InvoicePartnerSync.BACKFILL_JOB, InvoicePartnerSync.JOB_TIMEOUT) {
        val run = sync.backfill()
        if (run.more) requests.request(InvoicePartnerSync.BACKFILL_JOB)
        run.outcome("job.result.invoicePartnerLinks")
    }

    /** Sorts the open invoices again after a partner's decisions changed, a merge or a split, or the owner's tax number changed. */
    @Bean
    fun invoicesReclassifyJob(sync: InvoicePartnerSync) =
        Job(InvoicePartnerSync.RECLASSIFY_JOB, Schedule.OnRequest, InvoicePartnerSync.JOB_TIMEOUT, RetryPolicy.NONE) {
            val count = sync.reclassify()
            if (count == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text("job.result.reclassified", "count" to count))
        }
}
