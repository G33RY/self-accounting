package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.NavXmlMapping
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import org.springframework.stereotype.Component

/** An invoice's NAV report read again from its stored NAV XML, as the NAV sync maps it today. */
@Component
class StoredNavReports(
    private val storage: DocumentStorage,
    private val mapping: NavXmlMapping,
) {
    /** [invoice]'s report, or null when its stored XML is gone; fails when the XML does not hold the invoice. */
    fun of(invoice: Invoice): SourceInvoice? {
        val key = checkNotNull(invoice.nav.xmlKey) { "the invoice has a stored NAV XML" }
        if (!storage.exists(key)) return null
        val navNumber = invoice.navInvoiceNumber ?: invoice.invoiceNumber
        return mapping
            .map(storage.get(key), invoice.direction, invoice.nav.operation ?: NavOperation.CREATE)
            .firstOrNull { it.invoiceNumber == navNumber && it.report.modificationIndex == invoice.nav.modificationIndex }
            ?: error("its NAV XML holds no invoice $navNumber")
    }

    companion object {
        /** [report]'s lines as an invoice stores them. */
        fun lines(report: SourceInvoice): List<InvoiceLine> = report.lines.mapIndexed { i, l -> NavInvoiceImports.navLine(i + 1, l) }
    }
}
