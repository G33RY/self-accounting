package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.core.Issue

/** [invoiceId] added as `invoiceIds` to an issue raised for one invoice, so a merged issue can list every invoice. */
fun Issue.forInvoice(invoiceId: InvoiceId): Issue =
    if (params.containsKey("invoiceIds")) this else copy(params = params + ("invoiceIds" to invoiceId.toString()))
