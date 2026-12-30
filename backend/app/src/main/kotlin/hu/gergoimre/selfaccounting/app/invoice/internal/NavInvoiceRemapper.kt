package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Component

/** What one remap attempt did, for the run's alert: [details] name the invoice and anything the owner should know. */
class Attempt(
    val outcome: NavRemapOutcome,
    val details: List<Text>,
)

/**
 * One invoice of the NAV remap ([NavInvoiceRemaps]), read again from its stored NAV XML in the caller's
 * transaction, with the invoice locked: its lines and NAV's values of them corrected, audited and recorded.
 */
@Component
class NavInvoiceRemapper(
    private val repo: Invoices,
    private val remaps: NavRemapRepository,
    private val reports: StoredNavReports,
    private val audit: AuditLog,
) {
    fun remap(invoice: Invoice): Attempt {
        val number = invoice.invoiceNumber ?: "–"
        val source = reports.of(invoice) ?: return missing(invoice, number)
        val fresh = StoredNavReports.lines(source)
        val navBefore = invoice.navValues?.get(InvoiceFields.LINES)
        val navAfter = InvoiceFields.string(fresh)
        val ownerEdited = invoice.fieldSources[InvoiceFields.LINES] == FieldSource.OWNER
        val kept = mutableListOf<InvoiceLine>()
        val lines = if (invoice.source == InvoiceSourceKind.NAV) corrected(invoice, fresh, navBefore, ownerEdited, kept) else invoice.lines
        val sourceIssues = if (invoice.source == InvoiceSourceKind.NAV && !ownerEdited) source.issues else invoice.sourceIssues
        if (lines == invoice.lines && navAfter == navBefore && sourceIssues == invoice.sourceIssues) {
            remaps.record(invoice.id, NavRemapOutcome.UNCHANGED, null)
            return Attempt(NavRemapOutcome.UNCHANGED, keptDetails(number, kept))
        }
        repo.save(invoice.copy(lines = lines, sourceIssues = sourceIssues), withLines = true)
        remaps.rewriteNavLines(invoice.id, navAfter)
        audit.record(
            Actor.SYSTEM,
            AuditAction.INVOICE_REMAPPED,
            "invoice",
            invoice.id,
            mapOf(
                "number" to number,
                "linesBefore" to InvoiceFields.string(invoice.lines),
                "linesAfter" to InvoiceFields.string(lines),
                "navLinesBefore" to navBefore,
                "navLinesAfter" to navAfter,
                "keptLines" to kept.map { it.lineNo },
            ),
        )
        remaps.record(invoice.id, NavRemapOutcome.REMAPPED, null)
        return Attempt(
            NavRemapOutcome.REMAPPED,
            listOf(Catalog.text("alert.NAV_INVOICES_REMAPPED.corrected", "number" to number)) + keptDetails(number, kept),
        )
    }

    /**
     * [invoice]'s lines with NAV's [fresh] amounts; with [ownerEdited] lines, a line that is no longer as
     * NAV reported it ([navBefore]) is the owner's and stays, added to [kept] when NAV's figure differs.
     */
    private fun corrected(
        invoice: Invoice,
        fresh: List<InvoiceLine>,
        navBefore: String?,
        ownerEdited: Boolean,
        kept: MutableList<InvoiceLine>,
    ): List<InvoiceLine> {
        check(fresh.size == invoice.lines.size) { "its NAV XML has ${fresh.size} lines, the invoice ${invoice.lines.size}" }
        val reported = navBefore?.split(NAV_LINE_SEPARATOR)
        return invoice.lines.zip(fresh).map { (stored, nav) ->
            val asReported = reported?.getOrNull(stored.lineNo - 1) == InvoiceFields.string(listOf(stored))
            if (ownerEdited && !asReported) {
                if (!sameAmounts(stored, nav)) kept += stored
                stored
            } else {
                withAmounts(stored, nav)
            }
        }
    }

    /** The stored XML is gone: a NAV-sourced invoice blocks until the owner enters its lines; the owner is told either way. */
    private fun missing(
        invoice: Invoice,
        number: String,
    ): Attempt {
        if (invoice.source == InvoiceSourceKind.NAV) {
            val blocked =
                issue(
                    "NAV_XML_MISSING",
                    blocking = true,
                    "invoiceId" to invoice.id,
                    "invoiceIds" to invoice.id,
                    "number" to number,
                )
            repo.save(invoice.copy(sourceIssues = invoice.sourceIssues + blocked), withLines = false)
        }
        remaps.record(invoice.id, NavRemapOutcome.XML_MISSING, null)
        return Attempt(NavRemapOutcome.XML_MISSING, listOf(Catalog.text("alert.NAV_INVOICES_REMAPPED.xmlMissing", "number" to number)))
    }

    private fun keptDetails(
        number: String,
        kept: List<InvoiceLine>,
    ): List<Text> = kept.map { Catalog.text("alert.NAV_INVOICES_REMAPPED.kept", "number" to number, "line" to it.lineNo) }

    private fun sameAmounts(
        a: InvoiceLine,
        b: InvoiceLine,
    ) = InvoiceFields.string(listOf(a)) == InvoiceFields.string(listOf(b))

    private fun withAmounts(
        stored: InvoiceLine,
        nav: InvoiceLine,
    ) = stored.copy(
        netAmount = nav.netAmount,
        vatAmount = nav.vatAmount,
        grossAmount = nav.grossAmount,
        netHuf = nav.netHuf,
        vatHuf = nav.vatHuf,
        hufPrinted = nav.hufPrinted,
    )

    private companion object {
        const val NAV_LINE_SEPARATOR = "; "
    }
}
