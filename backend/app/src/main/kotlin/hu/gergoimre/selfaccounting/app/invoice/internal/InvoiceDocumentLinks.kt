package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.document.api.InvoicesFromDocuments
import hu.gergoimre.selfaccounting.app.fx.api.ForeignCurrencyDates
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

/** What the lower modules ask about invoices: the invoice made from a document, the dates converted at MNB rates. */
@Component
class InvoiceDocumentLinks(
    private val invoices: InvoiceLinkRepository,
) : InvoicesFromDocuments,
    ForeignCurrencyDates {
    override fun invoiceIdsOf(documents: Collection<DocumentId>): Map<DocumentId, UUID> =
        invoices.firstInvoiceByDocument(documents.map { it.value }).mapKeys { (document, _) -> DocumentId(document) }

    override fun foreignCurrencyDates(): Set<Pair<String, LocalDate>> = invoices.foreignCurrencyDates()
}
