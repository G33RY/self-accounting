package hu.gergoimre.selfaccounting.app.reconcile.internal

import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.FilingPaymentService
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChains
import hu.gergoimre.selfaccounting.app.platform.common.contentKey
import hu.gergoimre.selfaccounting.app.platform.common.firstDayOf
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.matching.OwnerExplanation
import hu.gergoimre.selfaccounting.core.reconcile.CheckResult
import hu.gergoimre.selfaccounting.core.reconcile.Reconciliation
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth

/**
 * The monthly reconciliation: core's [Reconciliation] checks on the year so far, up to the end of
 * the previous month. Each failed check is a WARNING alert, raised again only when its findings change.
 */
@Service
class ReconciliationService(
    private val profiles: ProfileService,
    private val inputs: FilingInputs,
    private val books: ReconciliationBooks,
    private val filedReturns: FiledVatReturnChecks,
    private val payments: FilingPaymentService,
    private val alerts: AlertService,
    private val ruleBook: RuleBook,
    private val clock: Clock,
    private val chains: InvoiceChains,
) {
    /** The sales that may be owed: not those of a chain a storno cancelled outright with nothing paid on it. */
    private fun owedOutbound(books: ReconciliationBooks.Books): List<InvoiceFacts> {
        val paid =
            books.credits.matches
                .flatMap { m -> m.allocations.map { it.invoice.id } }
                .toSet()
        val cancelled =
            chains
                .cancelledOut()
                .map { chain -> chain.map { "invoice:${it.value}" } }
                .filter { chain -> chain.none(paid::contains) }
                .flatten()
                .toSet()
        return books.outbound.classified
            .map { it.facts }
            .filter { it.id !in cancelled }
    }

    fun run(): List<CheckResult> {
        val profile = profiles.current()?.profile ?: return emptyList()
        val asOf = YearMonth.now(clock).minusMonths(1).atEndOfMonth()
        val from = maxOf(firstDayOf(asOf.year), profile.businessStart)
        if (asOf.isBefore(from)) return emptyList()
        val books = books.until(asOf)
        val inYear = books.rows.filter { !it.bookedAt.toLocalDate().isBefore(from) }
        val explanations =
            inYear.mapNotNull { t ->
                t.explainedNetHuf?.let { OwnerExplanation(t.dedupeKey, it, t.explanation.orEmpty()) }
            }

        val checks = mutableListOf<CheckResult>()
        checks += Reconciliation.outboundInvoicesPaidOrOpen(owedOutbound(books), books.credits, asOf)
        checks +=
            Reconciliation.creditsHaveInvoices(inYear.filter { it.isCredit }.map { it.toClassification() }, books.credits, explanations)
        checks += Reconciliation.noForeignVatCharged(books.inbound.classified)
        checks += Reconciliation.exemptSuppliersNotDeducted(books.inbound.classified)
        checks += Reconciliation.navPaymentsMatchPayables(payments.reconciliationResult(asOf), asOf)
        if (ruleBook.has(asOf.year)) {
            val revenue = inputs.revenue(profile, firstDayOf(asOf.year), asOf).items
            checks += Reconciliation.atalanyRevenueMatchesCredits(AtalanyEngine(ruleBook).computeYear(profile, asOf.year, revenue), revenue)
        }
        checks += filedReturns.checks(profile, from, asOf, books.navInvoiceIds)
        checks.filter { !it.passed }.forEach { raise(it, asOf) }
        return checks
    }

    /** A failed check as a WARNING alert, keyed by its findings so it is raised again only when they change. */
    private fun raise(
        check: CheckResult,
        asOf: LocalDate,
    ) {
        val findings = check.details.joinToString("; ") { it.english }
        val title = Text("check.${check.id.substringBefore(':')}.title", emptyMap(), check.title)
        val more = check.details.size - MAX_DETAILS
        alerts.raise(
            code = "RECONCILIATION_${check.id.substringBefore(':')}",
            severity = Severity.WARNING,
            text = Catalog.text("alert.RECONCILIATION_FAILED", "asOf" to asOf, "check" to title),
            dedupeKey = "reconcile:${check.id}:${contentKey(findings.toByteArray())}",
            details = check.details.take(MAX_DETAILS) + listOfNotNull(if (more > 0) Catalog.text("alert.more", "count" to more) else null),
        )
    }

    private companion object {
        const val MAX_DETAILS = 5
    }
}
