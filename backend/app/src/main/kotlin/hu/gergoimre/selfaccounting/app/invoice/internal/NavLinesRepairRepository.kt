package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository

/** The invoices whose stored lines are not NAV's although NAV reported them and the owner did not type them. */
@Repository
class NavLinesRepairRepository(
    private val dsl: DSLContext,
) {
    /**
     * Up to [limit] such invoices after [after] (from the start when null), by id: not cancelled, with a
     * stored NAV XML, and NAV's `lines` value other than the stored lines written the same way
     * (InvoiceFields.string: `rate|net|vat|gross`, numbers without trailing zeros, joined by "; ").
     */
    fun candidates(
        after: InvoiceId?,
        limit: Int,
    ): List<InvoiceId> =
        dsl
            .select(INVOICE.ID)
            .from(INVOICE)
            .where(INVOICE.NAV_XML_KEY.isNotNull)
            .and(INVOICE.STATUS.ne(InvoiceStatus.CANCELLED.name))
            .and(DSL.condition("({0} ->> 'lines') is not null", INVOICE.NAV_VALUES))
            .and(DSL.condition("({0} ->> 'lines') is distinct from 'OWNER'", INVOICE.FIELD_SOURCES))
            .and(DSL.condition("({0} ->> 'lines') is distinct from ($STORED_LINES)", INVOICE.NAV_VALUES, INVOICE.ID))
            .and(after?.let { INVOICE.ID.gt(it.value) } ?: DSL.noCondition())
            .orderBy(INVOICE.ID)
            .limit(limit)
            .fetch { InvoiceId(checkNotNull(it.value1()) { "invoice.id is null" }) }

    private companion object {
        /** The stored lines of invoice `{1}` as InvoiceFields.string writes them; null when it has none. */
        const val STORED_LINES =
            "select string_agg(concat_ws('|', " +
                "coalesce(trim_scale(l.vat_rate)::text, ''), coalesce(trim_scale(l.net_amount)::text, ''), " +
                "coalesce(trim_scale(l.vat_amount)::text, ''), coalesce(trim_scale(l.gross_amount)::text, '')" +
                "), '; ' order by l.line_no) from invoice_vat_line l where l.invoice_id = {1}"
    }
}
