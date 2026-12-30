package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE_NAV_REMAP
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.INVOICE_VAT_LINE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.time.Clock

/** How one remap attempt ended (`invoice_nav_remap.outcome`). */
enum class NavRemapOutcome { REMAPPED, UNCHANGED, XML_MISSING, FAILED }

/** The invoices the NAV remap still has to look at, and the one attempt recorded for each. */
@Repository
class NavRemapRepository(
    private val dsl: DSLContext,
    private val clock: Clock,
) {
    /**
     * Up to [limit] invoices with a stored NAV XML and no attempt yet, whose stored lines or NAV's values
     * of them have a line with a rate above 0, a net other than 0 and VAT 0, oldest first.
     */
    fun candidates(limit: Int): List<InvoiceId> =
        dsl
            .select(INVOICE.ID)
            .from(INVOICE)
            .where(INVOICE.NAV_XML_KEY.isNotNull)
            .and(DSL.notExists(DSL.selectOne().from(INVOICE_NAV_REMAP).where(INVOICE_NAV_REMAP.INVOICE_ID.eq(INVOICE.ID))))
            .and(
                DSL
                    .exists(
                        DSL
                            .selectOne()
                            .from(INVOICE_VAT_LINE)
                            .where(INVOICE_VAT_LINE.INVOICE_ID.eq(INVOICE.ID))
                            .and(INVOICE_VAT_LINE.VAT_RATE.gt(BigDecimal.ZERO))
                            .and(INVOICE_VAT_LINE.NET_AMOUNT.ne(BigDecimal.ZERO))
                            .and(INVOICE_VAT_LINE.VAT_AMOUNT.eq(BigDecimal.ZERO)),
                    ).or(DSL.condition("({0} ->> 'lines') ~ {1}", INVOICE.NAV_VALUES, DSL.inline(DAMAGED_NAV_LINE))),
            ).orderBy(INVOICE.ID)
            .limit(limit)
            .fetch { InvoiceId(it.value1()!!) }

    /** Records the attempt on [id]; a second record of the same invoice changes nothing. */
    fun record(
        id: InvoiceId,
        outcome: NavRemapOutcome,
        error: String?,
    ) {
        dsl
            .insertInto(INVOICE_NAV_REMAP)
            .set(INVOICE_NAV_REMAP.INVOICE_ID, id.value)
            .set(INVOICE_NAV_REMAP.ATTEMPTED_AT, clock.instant().utc())
            .set(INVOICE_NAV_REMAP.OUTCOME, outcome.name)
            .set(INVOICE_NAV_REMAP.LAST_ERROR, error)
            .onConflictDoNothing()
            .execute()
    }

    /**
     * Replaces NAV's `lines` value of [id] with [lines]: the one change ever made to NAV's values, when the
     * remap or the NAV lines repair read the stored XML again (Invoice.navValues).
     */
    fun rewriteNavLines(
        id: InvoiceId,
        lines: String?,
    ) {
        dsl
            .update(INVOICE)
            .set(
                INVOICE.NAV_VALUES,
                DSL.field(
                    "jsonb_set({0}, '{lines}', to_jsonb({1}::text))",
                    INVOICE.NAV_VALUES.dataType,
                    INVOICE.NAV_VALUES,
                    DSL.`val`(lines),
                ),
            ).where(INVOICE.ID.eq(id.value))
            .and(INVOICE.NAV_VALUES.isNotNull)
            .execute()
    }

    private companion object {
        /**
         * An entry of NAV's `lines` value (`rate|net|vat|gross`, entries joined by "; ", InvoiceFields.string)
         * with a rate above 0, a net other than 0 and VAT 0.
         */
        const val DAMAGED_NAV_LINE = "(^|; )0\\.[0-9]+\\|[^|]*[1-9][^|]*\\|0\\|"
    }
}
