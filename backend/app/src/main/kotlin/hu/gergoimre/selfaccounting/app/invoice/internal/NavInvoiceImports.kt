package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.document.api.DocumentStorage
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.ImportOutcome
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceKeys
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceLine
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceSourceKind
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.invoice.api.NavReport
import hu.gergoimre.selfaccounting.app.invoice.api.SourceInvoice
import hu.gergoimre.selfaccounting.app.invoice.api.SourceVatLine
import hu.gergoimre.selfaccounting.app.invoice.api.Verification
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.sha256Hex
import hu.gergoimre.selfaccounting.core.money.Forint
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock

/**
 * Idempotent import from NAV. The raw XML is archived and the NAV transaction id kept. An invoice
 * already present from a PDF is found by the dedupe key and merged ([NavInvoiceMerges]): an
 * unconfirmed draft takes NAV's data (the legally reported one), an owner-confirmed one keeps its
 * data and is only compared.
 */
@Component
class NavInvoiceImports(
    private val repo: Invoices,
    private val storage: DocumentStorage,
    private val classifier: InvoiceClassifier,
    private val forints: InvoiceForints,
    private val merges: NavInvoiceMerges,
    private val audit: AuditLog,
    private val stornoReviews: StornoReviews,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    fun import(
        source: SourceInvoice,
        actor: String,
    ): ImportOutcome {
        val key =
            InvoiceKeys.dedupeKey(
                source.direction,
                source.invoiceNumber,
                source.supplierTaxNumber,
                source.supplierEuVatNumber,
                source.supplierName,
            )
        val xmlKey = DocumentStorage.key("nav-xml", source.issueDate, sha256Hex(source.report.rawXml))
        storage.put(xmlKey, source.report.rawXml, "application/xml")
        val data = navData(source, xmlKey)
        // A modifying or storno invoice changes an earlier one: the owner looks at it before it counts,
        // unless it is a storno that mirrors its original (StornoReviews confirms it then).
        val status = if (source.isModification) InvoiceStatus.NEEDS_REVIEW else InvoiceStatus.CONFIRMED
        val id = tx.execute { repo.insert(InvoiceId(Ids.newId(clock)), data, key, status) }
        if (id == null) {
            key?.let(repo::findIdByDedupeKey)?.let {
                merges.mergeIntoExisting(repo.existing(it), data, status, actor)
                stornoReviews.touched(repo.existing(it))
            }
            return ImportOutcome.EXISTING
        }
        audit.record(
            actor,
            AuditAction.INVOICE_IMPORTED,
            "invoice",
            id,
            mapOf(
                "source" to "NAV",
                "number" to source.invoiceNumber,
                "operation" to source.report.operation.name,
                "navTransactionId" to source.report.transactionId,
            ),
        )
        forints.refresh(id)
        classifier.linkAndClassify(id)
        stornoReviews.touched(repo.existing(id))
        return ImportOutcome.CREATED
    }

    /** The invoice as NAV reported it, every value NAV-sourced; its XML is archived under [xmlKey]. */
    private fun navData(
        source: SourceInvoice,
        xmlKey: String,
    ): InvoiceData {
        val nav =
            NavReport(
                source.report.transactionId,
                source.report.operation,
                source.report.originalInvoiceNumber,
                source.report.modificationIndex,
                xmlKey,
            )
        val data =
            InvoiceData(
                direction = source.direction,
                source = InvoiceSourceKind.NAV,
                invoiceNumber = source.invoiceNumber,
                navInvoiceNumber = source.invoiceNumber,
                supplierName = source.supplierName,
                supplierTaxNumber = source.supplierTaxNumber,
                supplierEuVatNumber = source.supplierEuVatNumber,
                supplierCountry = source.supplierCountry,
                customerName = source.customerName,
                customerTaxNumber = source.customerTaxNumber,
                customerEuVatNumber = source.customerEuVatNumber,
                customerCountry = source.customerCountry,
                issueDate = source.issueDate,
                deliveryDate = source.deliveryDate,
                paymentDueDate = source.paymentDueDate,
                currency = source.currency,
                netAmount = source.netAmount,
                vatAmount = source.vatAmount,
                grossAmount = source.grossAmount,
                fxRate = source.exchangeRate,
                fxRateSource = source.exchangeRate?.let { "INVOICE" },
                lines = source.lines.mapIndexed { i, l -> navLine(i + 1, l) },
                nav = nav,
                customerVatStatus = source.customerVatStatus,
                periodicSettlement = source.periodicSettlement,
                sourceIssues = source.issues,
                verification = Verification.NAV_VERIFIED,
                supplierAddress = source.supplierAddress,
                customerAddress = source.customerAddress,
                supplierBankAccount = source.supplierBankAccount,
                supplierGroupMemberTaxNumber = source.supplierGroupMemberTaxNumber,
                customerGroupMemberTaxNumber = source.customerGroupMemberTaxNumber,
            )
        val values = InvoiceFields.values(data)
        return data.copy(navValues = values, fieldSources = values.filterValues { it != null }.mapValues { FieldSource.NAV })
    }

    companion object {
        /** Line [lineNo] of an invoice as NAV reported it: gross is net + VAT, forints printed when NAV gave both. */
        fun navLine(
            lineNo: Int,
            l: SourceVatLine,
        ) = InvoiceLine(
            lineNo = lineNo,
            description = l.description,
            vatRate = l.vatRate,
            netAmount = l.netAmount,
            vatAmount = l.vatAmount,
            grossAmount = l.netAmount + l.vatAmount,
            netHuf = l.netHuf?.let(Forint::of),
            vatHuf = l.vatHuf?.let(Forint::of),
            vatTreatment = null,
            deductibleShare = BigDecimal.ONE,
            taxPoint = null,
            vatExemptionCase = l.vatExemptionCase,
            vatOutOfScopeCase = l.vatOutOfScopeCase,
            domesticReverseCharge = l.domesticReverseCharge,
            supplyKind = l.supplyKind,
            advance = l.advance,
            hufPrinted = l.netHuf != null && l.vatHuf != null,
        )
    }
}
