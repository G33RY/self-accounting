package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.fx.api.FxRateService
import hu.gergoimre.selfaccounting.app.fx.events.MnbRatesStored
import hu.gergoimre.selfaccounting.app.invoice.api.CoreInvoices
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.JobOutcome
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.StartupJob
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.InvoiceItemFacts
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.ItemForints
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Duration

/**
 * An invoice's stored forint amounts, the ones the lists, the partner figures and the invoice page
 * show. A forint invoice's are its amounts. A foreign-currency invoice's are what its VAT return
 * counts (core's `FxConverter.vatForints`): forints printed on a line win, else the MNB rate of the
 * Áfa tv. 80. § day that the supply-date rule sets. A forint amount nobody can know yet (the supply
 * date undetermined, MNB's rate not stored) stays empty, never a guess; whatever can change it (a
 * correction, a new reading, NAV's data, a rate MNB published later) converts the invoice again.
 */
@Component
class InvoiceForints(
    private val repo: Invoices,
    private val core: CoreInvoices,
    private val fx: FxRateService,
    private val requests: JobRequests,
    private val tx: TransactionTemplate,
) {
    /** [invoice] with its forint amounts worked out again; nothing is written. */
    fun of(invoice: Invoice): Invoice = of(invoice, fx.vatConverter())

    private fun of(
        invoice: Invoice,
        converter: FxConverter,
    ): Invoice {
        val currency = invoice.currency?.let(CurrencyCode::ofOrNull)
        if (currency == Forint.HUF) return inForints(invoice)
        val facts = if (currency == null) null else core.facts(invoice).facts
        val lines = invoice.lines.map { line -> if (line.hufPrinted) line else converted(line, facts, converter) }
        val header = if (lines.isEmpty()) headerOnly(invoice, facts, converter) else summed(lines)
        return invoice.copy(lines = lines, netHuf = header?.first, vatHuf = header?.second, grossHuf = header?.let { it.first + it.second })
    }

    /** Converts [id] again and writes it when a forint amount changed. */
    fun refresh(id: InvoiceId) {
        tx.executeWithoutResult { write(repo.lockedExisting(id), fx.vatConverter()) }
    }

    /** Converts every invoice not cancelled again; how many changed. The job's work, and the backfill of older invoices. */
    fun refreshAll(): Int {
        val converter = fx.vatConverter()
        val ids = InvoiceDirection.entries.flatMap(repo::active).map { it.id }
        // Read again, locked, in the write's transaction, so a change made meanwhile is not written over.
        return ids.count { id -> tx.execute { write(repo.lockedExisting(id), converter) } == true }
    }

    /** Rates MNB published later convert the invoices that waited for them. */
    @ApplicationModuleListener
    fun onRatesStored(event: MnbRatesStored) =
        requests.request(JOB, Catalog.text("invoice.cause.ratesStored", "from" to event.from, "to" to event.to))

    private fun write(
        current: Invoice,
        converter: FxConverter,
    ): Boolean {
        val converted = of(current, converter)
        if (sameForints(current, converted)) return false
        repo.save(converted, withLines = true)
        return true
    }

    private fun inForints(invoice: Invoice): Invoice =
        invoice.copy(
            lines =
                invoice.lines.map { line ->
                    if (line.hufPrinted) {
                        line
                    } else {
                        line.copy(
                            netHuf = line.netAmount?.let(Forint::of),
                            vatHuf = line.vatAmount?.let(Forint::of),
                        )
                    }
                },
            netHuf = invoice.netAmount?.let(Forint::of),
            vatHuf = invoice.vatAmount?.let(Forint::of),
            grossHuf = invoice.grossAmount?.let(Forint::of),
        )

    /** The line at its VAT return's rate; empty when the invoice has no facts or the line none core could read. */
    private fun converted(
        line: InvoiceLine,
        facts: InvoiceFacts?,
        converter: FxConverter,
    ): InvoiceLine {
        val item = facts?.items?.firstOrNull { it.id == "${line.lineNo}" }
        // An EU goods acquisition converts at the rate of its own tax point (Áfa tv. 80. § (1) a)), as its VAT line does.
        val acquisition = line.vatTreatment == VatTreatment.EU_GOODS_PURCHASE
        val forints = if (facts == null || item == null) null else converter.vatForints(facts, item, acquisition) as? ItemForints.Converted
        return line.copy(netHuf = forints?.net, vatHuf = forints?.vat)
    }

    /** Net and VAT in forints, the lines' sums; unknown while any line's is. */
    private fun summed(lines: List<InvoiceLine>): Pair<Money, Money>? {
        if (lines.any { it.netHuf == null || it.vatHuf == null }) return null
        return lines.fold(Forint.ZERO) { sum, l -> sum + checkNotNull(l.netHuf) } to
            lines.fold(Forint.ZERO) { sum, l -> sum + checkNotNull(l.vatHuf) }
    }

    /** An invoice without lines: its totals at the rate of the day its supply converts at (no advance). */
    private fun headerOnly(
        invoice: Invoice,
        facts: InvoiceFacts?,
        converter: FxConverter,
    ): Pair<Money, Money>? {
        val net = invoice.netAmount ?: return null
        if (facts == null) return null
        val whole =
            InvoiceItemFacts(
                id = "invoice",
                netAmount = Money(net, facts.currency),
                vatAmount = Money(invoice.vatAmount ?: BigDecimal.ZERO, facts.currency),
            )
        val forints = converter.vatForints(facts, whole) as? ItemForints.Converted ?: return null
        return forints.net to forints.vat
    }

    private fun sameForints(
        a: Invoice,
        b: Invoice,
    ): Boolean =
        same(a.netHuf, b.netHuf) && same(a.vatHuf, b.vatHuf) && same(a.grossHuf, b.grossHuf) &&
            a.lines.zip(b.lines).all { (x, y) -> same(x.netHuf, y.netHuf) && same(x.vatHuf, y.vatHuf) }

    /** Equal amounts, whatever their scale (a stored 15200.00 is the 15200 just worked out). */
    private fun same(
        a: Money?,
        b: Money?,
    ): Boolean = if (a == null || b == null) a == b else a.amount.compareTo(b.amount) == 0

    companion object {
        const val JOB = "invoice-forints"
        val JOB_TIMEOUT: Duration = Duration.ofMinutes(5)
    }
}

@Configuration
class InvoiceForintJobs {
    /**
     * Converts the invoices again: at start (which fills in the invoices stored before their forint
     * amounts followed the VAT rule) and when MNB rates arrive.
     */
    @Bean
    fun invoiceForintsJob(forints: InvoiceForints) =
        StartupJob(InvoiceForints.JOB, InvoiceForints.JOB_TIMEOUT) {
            val changed = forints.refreshAll()
            if (changed == 0) JobOutcome.Idle else JobOutcome.Done(Catalog.text("job.result.invoiceForints", "count" to changed))
        }
}
