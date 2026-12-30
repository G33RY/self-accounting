package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChain
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChains
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceImpactAssessor
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.isChainMember
import hu.gergoimre.selfaccounting.app.invoice.events.InvoiceClassificationChanged
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Job
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration

/**
 * Purchase stornos that need no review: one that mirrors its confirmed original exactly is confirmed
 * with the original's line decisions ([InvoiceChains.autoConfirmable]); one confirmed so that no longer
 * does goes back to review. Runs as the [JOB] job whenever an invoice of a chain is imported or changes,
 * so a storno imported before its original is confirmed once the original arrives.
 */
@Component
class StornoReviews(
    private val repo: Invoices,
    private val chains: InvoiceChains,
    private val classifier: InvoiceClassifier,
    private val impact: InvoiceImpactAssessor,
    private val audit: AuditLog,
    private val requests: JobRequests,
    private val tx: TransactionTemplate,
) {
    /** Asks for a review run when [invoice] is in a chain: a member, or an original a member names. */
    fun touched(invoice: Invoice) {
        if (invoice.isChainMember || chains.of(invoice) != null) {
            requests.request(JOB, Catalog.text("invoice.cause.chain", "number" to (invoice.invoiceNumber ?: "–")))
        }
    }

    /** An original classified anew (e.g. after the owner's answer) may settle or unsettle its stornos. */
    @ApplicationModuleListener
    fun on(event: InvoiceClassificationChanged) {
        repo.find(event.invoiceId)?.let(::touched)
    }

    /** Reviews the purchase stornos; the number whose status changed. */
    fun reviewAll(): Int = repo.stornos(InvoiceDirection.INBOUND, InvoiceChains.MAX_STORNOS).count(::review)

    /** Confirms or withdraws one storno, under its row lock; true when its status changed. */
    private fun review(id: InvoiceId): Boolean {
        val withdrawn =
            tx.execute {
                val storno = repo.lockedExisting(id)
                val chain = chains.of(storno) ?: return@execute null
                val confirmable = chains.autoConfirmable(storno, chain)
                when {
                    storno.status == InvoiceStatus.NEEDS_REVIEW && confirmable -> {
                        confirm(storno, chain)
                        false
                    }

                    storno.status == InvoiceStatus.CONFIRMED && autoConfirmed(storno) && !confirmable -> {
                        withdraw(storno, chain)
                        true
                    }

                    else -> {
                        null
                    }
                }
            } ?: return false
        if (withdrawn) classifier.classify(id)
        impact.recompute(id, Actor.SYSTEM)
        return true
    }

    /** Confirmed, its lines taking the original's treatment and deductible share (the storno reverses exactly those). */
    private fun confirm(
        storno: Invoice,
        chain: InvoiceChain,
    ) {
        val base = checkNotNull(chain.base) { "a confirmable storno has its original" }
        val basis = Catalog.text(STORNO_BASIS, "number" to (base.invoiceNumber ?: "–"))
        val lines =
            storno.lines.map { line ->
                val original = originalLine(line, base) ?: return@map line
                line.copy(vatTreatment = original.vatTreatment, treatmentBasis = basis, deductibleShare = original.deductibleShare)
            }
        repo.save(
            storno.copy(
                status = InvoiceStatus.CONFIRMED,
                classificationStatus = ClassificationStatus.CONFIRMED,
                // Classification reasons are what the owner must decide; the lines carry the basis.
                classificationReasons = emptyList(),
                lines = lines,
            ),
            withLines = true,
        )
        audit.record(
            Actor.SYSTEM,
            AuditAction.STORNO_AUTO_CONFIRMED,
            "invoice",
            storno.id,
            mapOf("originalId" to base.id, "originalNumber" to base.invoiceNumber),
        )
    }

    /** Back to review, its lines sorted by the rules again. */
    private fun withdraw(
        storno: Invoice,
        chain: InvoiceChain,
    ) {
        repo.save(
            storno.copy(
                status = InvoiceStatus.NEEDS_REVIEW,
                classificationStatus = ClassificationStatus.UNCLASSIFIED,
                classificationReasons = emptyList(),
            ),
            withLines = false,
        )
        audit.record(
            Actor.SYSTEM,
            AuditAction.STORNO_AUTO_CONFIRM_WITHDRAWN,
            "invoice",
            storno.id,
            mapOf("originalId" to chain.base?.id, "issues" to chains.reviewIssues(storno, chain).map { it.code }),
        )
    }

    /** Confirmed by [confirm], not by the owner: every line carries the storno basis. */
    private fun autoConfirmed(storno: Invoice): Boolean =
        storno.lines.isNotEmpty() && storno.lines.all { it.treatmentBasis?.key == STORNO_BASIS }

    /** The original's line a storno line reverses: the same line number at the same rate, else the first at that rate. */
    private fun originalLine(
        line: InvoiceLine,
        base: Invoice,
    ): InvoiceLine? {
        val rate = line.vatRate

        fun sameRate(other: InvoiceLine) = if (rate == null) other.vatRate == null else other.vatRate?.compareTo(rate) == 0
        return base.lines.firstOrNull { it.lineNo == line.lineNo && sameRate(it) } ?: base.lines.firstOrNull(::sameRate)
    }

    companion object {
        const val JOB = "storno-review"
        const val STORNO_BASIS = "classification.stornoOfOriginal"
        val TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}

@Configuration
class StornoReviewJobs {
    /** Confirms the purchase stornos that mirror their original, and withdraws those that no longer do. */
    @Bean
    fun stornoReviewJob(reviews: StornoReviews) =
        Job(StornoReviews.JOB, Schedule.OnRequest, StornoReviews.TIMEOUT, RetryPolicy.NONE) {
            val count = reviews.reviewAll()
            if (count == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text("job.result.stornoReviews", "count" to count))
        }
}
