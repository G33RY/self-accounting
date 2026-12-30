package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE_VAT_LINE
import org.jooq.DSLContext
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.UUID

/** What the lower modules (document, fx) need to know about invoices, read from `invoice` and its lines. */
@Repository
class InvoiceLinkRepository(
    private val dsl: DSLContext,
) {
    /** The (currency, date) pairs the invoices that count are converted at: issue, delivery, payment and tax-point dates. */
    fun foreignCurrencyDates(): Set<Pair<String, LocalDate>> {
        val counts = INVOICE.CURRENCY.ne(HUF_CODE).and(INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name))
        return dsl
            .select(INVOICE.CURRENCY, INVOICE.ISSUE_DATE)
            .from(INVOICE)
            .where(counts.and(INVOICE.ISSUE_DATE.isNotNull))
            .union(
                dsl
                    .select(INVOICE.CURRENCY, INVOICE.DELIVERY_DATE)
                    .from(INVOICE)
                    .where(counts.and(INVOICE.DELIVERY_DATE.isNotNull)),
            ).union(
                // An advance is converted at the rate of the day it was paid (Áfa tv. 80. § (1) a)).
                dsl
                    .select(INVOICE.CURRENCY, INVOICE.PAID_DATE)
                    .from(INVOICE)
                    .where(counts.and(INVOICE.PAID_DATE.isNotNull)),
            ).union(
                dsl
                    .select(INVOICE.CURRENCY, INVOICE_VAT_LINE.TAX_POINT)
                    .from(INVOICE_VAT_LINE)
                    .join(INVOICE)
                    .on(INVOICE.ID.eq(INVOICE_VAT_LINE.INVOICE_ID))
                    .where(counts.and(INVOICE_VAT_LINE.TAX_POINT.isNotNull)),
            ).fetch { r ->
                checkNotNull(r.value1()) { "currency is null" }.trim().uppercase() to checkNotNull(r.value2()) { "date is null" }
            }.toSet()
    }

    /** The first invoice (by id) made from each of [documents] that has one. */
    fun firstInvoiceByDocument(documents: Collection<UUID>): Map<UUID, UUID> =
        if (documents.isEmpty()) {
            emptyMap()
        } else {
            dsl
                .selectDistinct(INVOICE.DOCUMENT_ID, INVOICE.ID)
                .on(INVOICE.DOCUMENT_ID)
                .from(INVOICE)
                .where(INVOICE.DOCUMENT_ID.`in`(documents))
                .orderBy(INVOICE.DOCUMENT_ID, INVOICE.ID)
                .fetch { r -> checkNotNull(r.value1()) { "document_id is null" } to checkNotNull(r.value2()) { "id is null" } }
                .toMap()
        }
}

private const val HUF_CODE = "HUF"
