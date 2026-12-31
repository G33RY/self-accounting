package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceImpactAssessor
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.ReadingIssues
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/**
 * NAV's lines of an invoice the app read from its document: the one rule for a NAV report merged into
 * it and for the repair of invoices merged before this rule. NAV's lines replace the reading's in full
 * (added, changed and removed lines), unless the owner typed the lines. A line the owner classified by
 * hand keeps its treatment only while NAV still has it with the same figures.
 */
@Component
class NavLines(
    private val repo: Invoices,
    private val forints: InvoiceForints,
    private val classifier: InvoiceClassifier,
    private val corrections: InvoiceImpactAssessor,
    private val assetLinks: InvoiceAssetLinks,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    /**
     * Gives [invoice] NAV's [nav] lines as [takenOver] says, audited, and computes again what follows from
     * them: forints, treatments and tax points, and the returns (a filed one is alerted for self-revision,
     * never changed). False when its lines stay.
     */
    fun takeOver(
        invoice: Invoice,
        nav: List<InvoiceLine>,
        actor: String,
    ): Boolean {
        val taken = takenOver(invoice, nav) ?: return false
        tx.executeWithoutResult {
            saved(invoice, forints.of(taken))
            audit.record(
                actor,
                AuditAction.INVOICE_LINES_FROM_NAV,
                "invoice",
                invoice.id,
                mapOf("changes" to InvoiceFields.diff(InvoiceFields.values(invoice), InvoiceFields.values(taken))),
            )
        }
        recompute(invoice, actor)
        return true
    }

    /**
     * Saves [after], whose lines NAV's replaced those of [before], recording each asset link the new lines could not
     * carry as lost (it waits for the owner). Run in a transaction.
     */
    fun saved(
        before: Invoice,
        after: Invoice,
    ) {
        repo.save(after, withLines = true)
        assetLinks.recordLost(before.id, before.lines, after.lines)
    }

    /** What follows from [invoice]'s new NAV data: its partner link and treatments, then the returns (a filed one is alerted). */
    fun recompute(
        invoice: Invoice,
        actor: String,
    ) {
        classifier.linkAndClassify(invoice.id)
        corrections.recompute(invoice.id, actor)
    }

    companion object {
        /** [a] and [b] carry the same figures: rate, net, VAT and gross, as [InvoiceFields.string] writes a line. */
        fun sameFigures(
            a: InvoiceLine,
            b: InvoiceLine,
        ): Boolean = InvoiceFields.string(listOf(a)) == InvoiceFields.string(listOf(b))

        /** [invoice] with [nav] as its lines, or null when its lines stay: the owner typed them, or they are NAV's already. */
        fun takenOver(
            invoice: Invoice,
            nav: List<InvoiceLine>,
        ): Invoice? {
            if (nav.isEmpty() || ownerTyped(invoice)) return null
            if (InvoiceFields.string(invoice.lines) == InvoiceFields.string(nav)) return null
            val ownerClassified = invoice.classificationStatus == ClassificationStatus.CONFIRMED
            val unmatched = invoice.lines.filter { ownerClassified }.toMutableList()
            val classified =
                nav.map { line ->
                    val same = unmatched.firstOrNull { sameFigures(it, line) } ?: return@map line
                    unmatched.remove(same)
                    line.copy(
                        vatTreatment = same.vatTreatment,
                        deductibleShare = same.deductibleShare,
                        taxPoint = same.taxPoint,
                        treatmentBasis = same.treatmentBasis,
                    )
                }
            val lines = AssetLinkCarry.carried(invoice.lines, classified)
            val stillClassified = ownerClassified && lines.all { it.vatTreatment != null }
            return invoice.copy(
                lines = lines,
                sourceIssues = ReadingIssues.replaced(invoice.sourceIssues),
                fieldSources = invoice.fieldSources + (InvoiceFields.LINES to FieldSource.NAV),
                classificationStatus = if (stillClassified) invoice.classificationStatus else ClassificationStatus.UNCLASSIFIED,
                classificationReasons = if (stillClassified) invoice.classificationReasons else emptyList(),
            )
        }

        /** The owner typed [invoice]'s lines: they stay whatever NAV reports. */
        fun ownerTyped(invoice: Invoice) = invoice.fieldSources[InvoiceFields.LINES] == FieldSource.OWNER
    }
}
