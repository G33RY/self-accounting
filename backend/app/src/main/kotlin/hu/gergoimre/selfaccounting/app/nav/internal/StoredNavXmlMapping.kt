package hu.gergoimre.selfaccounting.app.nav.internal

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.NavXmlMapping
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataCodec
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDataMapper
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceOperation
import org.springframework.stereotype.Component
import hu.gergoimre.selfaccounting.nav.onlineszamla.InvoiceDirection as NavDirection

/** [NavXmlMapping] through the same decoder and [NavInvoiceSource.toSource] the NAV sync uses. */
@Component
class StoredNavXmlMapping : NavXmlMapping {
    override fun map(
        xml: ByteArray,
        direction: InvoiceDirection,
        operation: NavOperation,
    ): List<SourceInvoice> {
        val navOperation = InvoiceOperation.valueOf(operation.name)
        val data = InvoiceDataCodec.decode(xml, compressed = false)
        return InvoiceDataMapper
            .toNavInvoices(data, NavDirection.valueOf(direction.name), navOperation)
            .map { NavInvoiceSource.toSource(it, navOperation, direction, xml, transactionId = null) }
    }
}
