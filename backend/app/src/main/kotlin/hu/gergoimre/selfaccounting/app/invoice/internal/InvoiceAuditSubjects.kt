package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names an invoice in the audit log by its number and partner. */
@Component
class InvoiceAuditSubjects(
    private val invoices: InvoiceRepository,
) : AuditSubjects {
    override val types = setOf("invoice")

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> =
        invoices.findAll(refs.mapNotNull(Ids::parseOrNull).map(::InvoiceId)).associate { invoice ->
            val partner = if (invoice.direction == InvoiceDirection.INBOUND) invoice.supplierName else invoice.customerName
            invoice.id.toString() to
                AuditSubject(
                    Catalog.text(
                        "audit.subject.invoice",
                        "number" to (invoice.invoiceNumber?.takeIf { it.isNotBlank() } ?: Catalog.text("audit.subject.invoice.noNumber")),
                        "partner" to (partner?.takeIf { it.isNotBlank() } ?: Catalog.text("audit.subject.invoice.noPartner")),
                    ),
                )
        }
}
