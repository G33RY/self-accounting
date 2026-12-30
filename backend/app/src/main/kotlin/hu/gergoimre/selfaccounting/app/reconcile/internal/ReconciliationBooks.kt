package hu.gergoimre.selfaccounting.app.reconcile.internal

import hu.gergoimre.selfaccounting.app.bank.api.BankTransactionService
import hu.gergoimre.selfaccounting.app.bank.api.StoredBankTransaction
import hu.gergoimre.selfaccounting.app.filing.api.ClassifiedInvoices
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.partner.api.PartnerDecisions
import hu.gergoimre.selfaccounting.core.matching.InvoiceMatchResult
import org.springframework.stereotype.Component
import java.time.LocalDate

/** The books the reconciliation checks: the active invoices classified, and the bank rows matched to the sales. */
@Component
class ReconciliationBooks(
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val partnerDecisions: PartnerDecisions,
    private val bank: BankTransactionService,
) {
    data class Books(
        val outbound: ClassifiedInvoices,
        val inbound: ClassifiedInvoices,
        /** Every bank row booked up to the reconciliation day. */
        val rows: List<StoredBankTransaction>,
        val credits: InvoiceMatchResult,
    ) {
        /** The fact ids of the invoices that came from NAV. */
        val navInvoiceIds: Set<String>
            get() =
                (outbound.byFactsId.values + inbound.byFactsId.values)
                    .filter { it.first.source == InvoiceSourceKind.NAV }
                    .map { it.second.facts.id }
                    .toSet()
    }

    fun until(asOf: LocalDate): Books {
        val decisions = partnerDecisions.memory()
        val outbound = inputs.classify(invoices.active(InvoiceDirection.OUTBOUND), decisions)
        val inbound = inputs.classify(invoices.active(InvoiceDirection.INBOUND), decisions)
        val rows = bank.bookedUntil(asOf)
        return Books(outbound, inbound, rows, inputs.match(rows, outbound, decisions, emptyMap(), inputs.cash(outbound, asOf).payments))
    }
}
