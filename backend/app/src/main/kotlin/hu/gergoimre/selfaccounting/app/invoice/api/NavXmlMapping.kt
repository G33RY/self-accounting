package hu.gergoimre.selfaccounting.app.invoice.api

/**
 * NAV's InvoiceData XML as stored on import, mapped again as the NAV sync maps it today: one invoice
 * per data report, one per batchInvoice of a batch modification (the nav module implements it;
 * invoice cannot depend on nav). Throws when the bytes are not NAV InvoiceData.
 */
fun interface NavXmlMapping {
    fun map(
        xml: ByteArray,
        direction: InvoiceDirection,
        operation: NavOperation,
    ): List<SourceInvoice>
}
