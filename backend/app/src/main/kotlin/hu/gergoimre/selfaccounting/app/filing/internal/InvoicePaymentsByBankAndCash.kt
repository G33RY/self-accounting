package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.CreditInvoices
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.filing.api.ClassifiedInvoices
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLastPayment
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePayment
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePayments
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.PaidInvoices
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.core.matching.InvoiceMatchResult
import hu.gergoimre.selfaccounting.core.matching.PaymentAllocation
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.LocalDate

/**
 * What pays each invoice today. A sale that is not cancelled is paid by what revenue counts: core's
 * matcher over every credit booked until today (the owner's links included) and every cash payment,
 * so the invoice list, the bank's invoice picker and the invoice's page agree with the returns. Any
 * other invoice (a purchase, a cancelled sale) is paid by the bank rows linked to it. A sale whose
 * facts are too incomplete for revenue to count has no entry. The same match tells which sales a
 * credit pays ([CreditInvoices]).
 */
@Component
class InvoicePaymentsByBankAndCash(
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val bank: BankTransactionService,
    private val linked: PaidInvoices,
    private val partnerDecisions: PartnerDecisions,
    private val clock: Clock,
) : InvoicePayments,
    CreditInvoices {
    override fun of(invoices: Collection<Invoice>): Map<InvoiceId, InvoicePayment> {
        val (sales, others) = invoices.partition { it.direction == InvoiceDirection.OUTBOUND && it.status != InvoiceStatus.CANCELLED }
        val rows = linked.payments(others.map { it.id }.toSet())
        val byOthers =
            others.mapNotNull { invoice ->
                val paying = rows[invoice.id].orEmpty()
                InvoicePayment
                    .of(invoice, paying.map { it.amount }, lastPayment = InvoiceLastPayment.of(paying.map { it.bookedOn }))
                    ?.let { invoice.id to it }
            }
        return sales(sales) + byOthers
    }

    override fun paidBy(credit: StoredBankTransaction): List<InvoiceId>? {
        if (!inputs.countsAsRevenue(credit)) return null
        val (outbound, result) = todaysMatch()
        return result.matches
            .filter { it.transaction.dedupeKey == credit.dedupeKey }
            .flatMap { it.allocations }
            .mapNotNull { outbound.byFactsId[it.invoice.id]?.first?.id }
            .distinct()
    }

    /** Core's match of today's credits and cash to the sales, with the sales it ran on. */
    private fun todaysMatch(): Pair<ClassifiedInvoices, InvoiceMatchResult> {
        val decisions = partnerDecisions.memory()
        val outbound = inputs.classify(invoices.active(InvoiceDirection.OUTBOUND), decisions)
        // Every cash payment, even one dated later: what it pays is no longer unpaid.
        val cash = inputs.cash(outbound, LocalDate.MAX).payments
        return outbound to inputs.match(bank.bookedUntil(LocalDate.now(clock)), outbound, decisions, emptyMap(), cash)
    }

    private fun sales(sales: List<Invoice>): Map<InvoiceId, InvoicePayment> {
        if (sales.isEmpty()) return emptyMap()
        val (outbound, result) = todaysMatch()
        val byBank = amounts(result.matches.flatMap { it.allocations })
        val inCash = amounts(result.cash.map { it.allocation })
        val bankDays =
            result.matches
                .flatMap { match ->
                    match.allocations.filterNot { it.amount.isZero }.map {
                        it.invoice.id to
                            match.transaction.bookedAt.toLocalDate()
                    }
                }.groupBy({ it.first }, { it.second })
        val cashDays = result.cash.filterNot { it.allocation.amount.isZero }.groupBy({ it.allocation.invoice.id }, { it.payment.date })
        return sales
            .filter { inputs.factsId(it.id) in outbound.byFactsId }
            .mapNotNull { invoice ->
                val factsId = inputs.factsId(invoice.id)
                val last = InvoiceLastPayment.of(bankDays[factsId].orEmpty(), cashDays[factsId].orEmpty())
                InvoicePayment.of(invoice, byBank[factsId].orEmpty(), inCash[factsId].orEmpty(), last)?.let { invoice.id to it }
            }.toMap()
    }

    /** The allocated amounts by core facts id, each in its invoice's currency. */
    private fun amounts(allocations: List<PaymentAllocation>) = allocations.groupBy({ it.invoice.id }, { it.amount })
}
