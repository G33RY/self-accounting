package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.OffsetDateTime

/**
 * NAV's report of an invoice the app already holds (read from a document, or reported before): a
 * NAV-sourced invoice gets its report, a confirmed one keeps the owner's data next to NAV's and a
 * difference is alerted, a draft takes NAV's data.
 */
@Component
class NavInvoiceMerges(
    private val repo: Invoices,
    private val classifier: InvoiceClassifier,
    private val forints: InvoiceForints,
    private val navLines: NavLines,
    private val assetLinks: InvoiceAssetLinks,
    private val questions: QuestionService,
    private val alerts: AlertService,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    fun mergeIntoExisting(
        existing: Invoice,
        nav: InvoiceData,
        status: InvoiceStatus,
        actor: String,
    ) {
        when {
            existing.source == InvoiceSourceKind.NAV -> {
                if (existing.nav.transactionId == null || existing.nav.xmlKey == null || existing.navValues == null) {
                    repo.save(existing.copy(nav = nav.nav, navValues = nav.navValues), withLines = false)
                }
            }

            existing.status == InvoiceStatus.CONFIRMED -> {
                compareWithConfirmed(existing, nav, actor)
            }

            else -> {
                replaceDraft(existing, nav, status, actor)
            }
        }
    }

    /**
     * The owner confirmed the document's data: it stays, NAV's report is kept next to it and a difference
     * is alerted. The lines are NAV's ([NavLines]) unless the owner typed them: confirming a reading does not
     * make its lines the owner's.
     */
    private fun compareWithConfirmed(
        existing: Invoice,
        nav: InvoiceData,
        actor: String,
    ) {
        repo.save(
            existing.copy(
                navInvoiceNumber = nav.invoiceNumber,
                nav = nav.nav,
                customerVatStatus = nav.customerVatStatus,
                navValues = nav.navValues,
                supplierAddress = existing.supplierAddress ?: nav.supplierAddress,
                customerAddress = existing.customerAddress ?: nav.customerAddress,
                supplierBankAccount = existing.supplierBankAccount ?: nav.supplierBankAccount,
                supplierGroupMemberTaxNumber = nav.supplierGroupMemberTaxNumber,
                customerGroupMemberTaxNumber = nav.customerGroupMemberTaxNumber,
            ),
            withLines = false,
        )
        // NAV names the partner by its group member number or adds its address: the link may get stronger.
        classifier.relink(existing.id)
        navLines.takeOver(repo.existing(existing.id), nav.lines, actor)
        val differs = existing.grossAmount?.compareTo(nav.grossAmount) != 0 || existing.currency != nav.currency
        if (!differs) return
        alerts.raise(
            code = "NAV_DIFFERS_FROM_DOCUMENT",
            severity = Severity.WARNING,
            text =
                Catalog.text(
                    "alert.NAV_DIFFERS_FROM_DOCUMENT",
                    "number" to existing.invoiceNumber,
                    "navGross" to nav.grossAmount,
                    "navCurrency" to nav.currency,
                    "gross" to existing.grossAmount,
                    "currency" to existing.currency,
                ),
            dedupeKey = "nav-differs:${existing.id}",
            subjectType = "invoice",
            subjectId = existing.id,
        )
    }

    /** An unconfirmed draft takes NAV's data; the fields NAV changed or owns become NAV-sourced. */
    private fun replaceDraft(
        existing: Invoice,
        nav: InvoiceData,
        status: InvoiceStatus,
        actor: String,
    ) {
        // The invoice is confirmed by NAV only when NAV covers it fully.
        val covered = nav.lines.isNotEmpty() && nav.sourceIssues.none { it.blocking }
        val before = InvoiceFields.values(existing)
        val merged = merged(existing, nav, if (covered) status else InvoiceStatus.NEEDS_REVIEW, if (covered) actor else null)
        val after = InvoiceFields.values(merged)
        val fromNav =
            InvoiceFields.NAMES.filter {
                before[it] != after[it] ||
                    (it in InvoiceFields.NAV_AUTHORITATIVE && after[it] != null)
            }
        val withSources =
            forints.of(
                merged.copy(
                    fieldSources =
                        existing.fieldSources + fromNav.filter { after[it] != null }.associateWith { FieldSource.NAV },
                ),
            )
        tx.executeWithoutResult {
            repo.save(withSources, withLines = true)
            assetLinks.recordLost(existing.id, existing.lines, withSources.lines)
        }
        if (covered) questions.cancelOpen("invoice", existing.id, QuestionKind.MANUAL_ENTRY)
        audit.record(
            actor,
            AuditAction.INVOICE_REPLACED_BY_NAV,
            "invoice",
            existing.id,
            mapOf(
                "navTransactionId" to nav.nav.transactionId,
                "covered" to covered,
                "changes" to InvoiceFields.diff(before, after),
            ),
        )
        navLines.recompute(existing, actor)
    }

    /**
     * NAV wins for the amounts, dates, tax numbers and lines (unless the owner typed the lines); a name or
     * wording the document has is kept. [verifiedBy] is set when NAV covers the invoice fully, which makes it NAV-verified.
     */
    private fun merged(
        existing: Invoice,
        nav: InvoiceData,
        status: InvoiceStatus,
        verifiedBy: String?,
    ): Invoice =
        existing.copy(
            source = InvoiceSourceKind.NAV,
            navInvoiceNumber = nav.navInvoiceNumber,
            supplierName = existing.supplierName ?: nav.supplierName,
            supplierTaxNumber = nav.supplierTaxNumber,
            supplierEuVatNumber = nav.supplierEuVatNumber,
            supplierCountry = existing.supplierCountry ?: nav.supplierCountry,
            customerName = existing.customerName ?: nav.customerName,
            customerTaxNumber = nav.customerTaxNumber,
            customerEuVatNumber = nav.customerEuVatNumber,
            customerCountry = existing.customerCountry ?: nav.customerCountry,
            issueDate = nav.issueDate,
            deliveryDate = nav.deliveryDate,
            paymentDueDate = nav.paymentDueDate,
            currency = nav.currency,
            netAmount = nav.netAmount,
            vatAmount = nav.vatAmount,
            grossAmount = nav.grossAmount,
            fxRate = nav.fxRate,
            fxRateSource = nav.fxRateSource,
            status = status,
            classificationStatus = ClassificationStatus.UNCLASSIFIED,
            classificationReasons = emptyList(),
            nav = nav.nav,
            customerVatStatus = nav.customerVatStatus,
            periodicSettlement = nav.periodicSettlement,
            sourceIssues = nav.sourceIssues,
            lines = if (NavLines.ownerTyped(existing)) existing.lines else AssetLinkCarry.carried(existing.lines, nav.lines),
            navValues = nav.navValues,
            verification = if (verifiedBy != null) Verification.NAV_VERIFIED else existing.verification,
            verifiedAt = if (verifiedBy != null) OffsetDateTime.now(clock) else existing.verifiedAt,
            verifiedBy = verifiedBy ?: existing.verifiedBy,
            supplierAddress = existing.supplierAddress ?: nav.supplierAddress,
            customerAddress = existing.customerAddress ?: nav.customerAddress,
            supplierBankAccount = existing.supplierBankAccount ?: nav.supplierBankAccount,
            supplierGroupMemberTaxNumber = nav.supplierGroupMemberTaxNumber,
            customerGroupMemberTaxNumber = nav.customerGroupMemberTaxNumber,
        )
}
