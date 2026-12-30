package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.filing.api.NavDocument
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.filing.internal.FilingRepository
import hu.gergoimre.selfaccounting.app.filing.internal.existing
import hu.gergoimre.selfaccounting.app.fx.api.BaseRateService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSchema
import hu.gergoimre.selfaccounting.nav.eafa.DeclarationSummaryFigures
import hu.gergoimre.selfaccounting.nav.eafa.VersionQuery
import hu.gergoimre.selfaccounting.nav.eafa.declaration.EafaXmlWriter
import hu.gergoimre.selfaccounting.nav.eafa.declaration.ModificationReference
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.ZoneOffset

/** One document ready to upload, or why it cannot be. */
sealed interface EafaUpload {
    data class Ready(
        val xml: ByteArray,
        val summary: DeclarationSummaryFigures?,
        val lineInvoices: List<LineInvoice>,
    ) : EafaUpload

    data class Blocked(
        val issues: List<Issue>,
    ) : EafaUpload
}

/**
 * Reads what one `eafa_submission` row's document is built from (the approved version, its invoices
 * now, the owner's identifiers, the earlier return a self-check or correction modifies) and writes its
 * XML with [EafaDocumentBuilder], at the version NAV gives next.
 */
@Component
class EafaDrafts(
    private val filings: FilingRepository,
    private val submissions: EafaSubmissionRepository,
    private val inputs: FilingInputs,
    private val invoices: Invoices,
    private val profiles: ProfileService,
    private val baseRates: BaseRateService,
    private val props: AppProperties,
    private val json: Json,
) {
    fun vatOf(filing: Filing): VatResultSnapshot? =
        filing.result["vat"]?.let { json.mapper.convertValue(it, VatResultSnapshot::class.java) }

    /** The period's frequency as NAV has the taxpayer registered, or null when the profile does not say. */
    fun frequency(filing: Filing): String? =
        profiles
            .current()
            ?.profile
            ?.vatFrequencyOn(filing.periodStart)
            ?.name

    /** The header combination whose highest version NAV reports for [row]. */
    fun versionQuery(
        filing: Filing,
        row: EafaRow,
        frequency: String,
    ) = VersionQuery(schema(row.document), filing.periodStart, filing.periodEnd, row.method, frequency, row.navCorrection)

    /** [row]'s document at NAV version [version]. */
    fun build(
        filing: Filing,
        row: EafaRow,
        frequency: String,
        version: Int,
        today: LocalDate,
    ): EafaUpload {
        val vat = vatOf(filing) ?: return EafaUpload.Blocked(listOf(issue("EAFA_NO_RESULT", blocking = true)))
        val period = inputs.vatLines(filing.periodStart, filing.periodEnd)
        val documents =
            invoices.findAll(period.invoiceIds).associate { invoice ->
                val sale = invoice.direction == InvoiceDirection.OUTBOUND
                invoice.id to
                    SourceDocument(
                        number = invoice.invoiceNumber,
                        issueDate = invoice.issueDate,
                        partnerName = if (sale) invoice.customerName else invoice.supplierName,
                        partnerTaxNumber = if (sale) invoice.customerTaxNumber else invoice.supplierTaxNumber,
                    )
            }
        val source =
            EafaSource(
                ApprovedReturn(filing.periodStart, filing.periodEnd, filing.inputInvoiceIds, vat),
                period.lines,
                period.invoiceIds,
                documents,
                period.issues,
            )
        val reference = row.referenceProcessingId?.let { ModificationReference(it, checkNotNull(row.referenceIndex), row.barCode) }
        val header = VatHeaderPlan(props.nav.taxNumberBase, frequency, version, row.method, row.navCorrection, reference)
        val filer = StatementFiler(props.ownEuVatNumber, props.nav.taxNumber, props.ownerTaxId, surname = null, firstName = null)
        val draft = EafaDocumentBuilder.build(source, header, filer)
        if (draft.issues.isNotEmpty()) return EafaUpload.Blocked(draft.issues)
        return when (row.document) {
            NavDocument.VAT_DECLARATION -> vatDeclaration(filing, row, draft, today)
            NavDocument.A60 -> a60(filing, row, draft, version)
        }
    }

    private fun vatDeclaration(
        filing: Filing,
        row: EafaRow,
        draft: EafaDraft,
        today: LocalDate,
    ): EafaUpload {
        val document = checkNotNull(draft.vat)
        if (row.method != SELF_CHECK) return EafaUpload.Ready(EafaXmlWriter.vatDeclaration(document), document.summary, draft.lineInvoices)
        val earlierFiling = filings.existing(checkNotNull(filing.revisesFilingId) { "a self-check revises a filing" })
        val earlier =
            submissions.forFiling(earlierFiling.id).first { it.document == NavDocument.VAT_DECLARATION }
        val earlierSummary = checkNotNull(earlier.summary) { "a submitted return has its summary" }
        val change =
            SelfCheckSheets.Change(
                oldPayable = earlierSummary.payableTax ?: 0,
                newPayable = document.summary.payableTax ?: 0,
                oldCarryForward = earlierSummary.transferableTax ?: 0,
                newCarryForward = document.summary.transferableTax ?: 0,
                repeated = earlier.method == SELF_CHECK,
                dueDate =
                    earlierFiling.deadline
                        ?: return EafaUpload.Blocked(listOf(issue("EAFA_SELF_CHECK_MANUAL", blocking = true, variant = "noDeadline"))),
                selfCheckDate = today,
                originalSubmitted = earlier.submittedAt?.atZoneSameInstant(ZoneOffset.UTC)?.toLocalDate(),
            )
        return when (val sheet = SelfCheckSheets.sheet(change, baseRates.selfCheckSurcharge())) {
            is SelfCheckSheets.Outcome.Blocked -> {
                EafaUpload.Blocked(listOf(sheet.issue))
            }

            is SelfCheckSheets.Outcome.Sheet -> {
                val selfCheck = document.copy(originalSummary = earlierSummary, selfCheck = sheet.sheet)
                EafaUpload.Ready(EafaXmlWriter.vatDeclaration(selfCheck), selfCheck.summary, draft.lineInvoices)
            }
        }
    }

    private fun a60(
        filing: Filing,
        row: EafaRow,
        draft: EafaDraft,
        version: Int,
    ): EafaUpload {
        val base = checkNotNull(draft.a60) { "an A60 row is opened only for a return with A60 lines" }
        val document =
            if (row.method == CORRECTION) {
                val earlier = vatOf(filings.existing(checkNotNull(filing.revisesFilingId) { "a correction revises a filing" }))
                val reference = ModificationReference(checkNotNull(row.referenceProcessingId), checkNotNull(row.referenceIndex))
                EafaStatementBuilder.a60Correction(base, earlier?.a60.orEmpty(), reference)
                    ?: return EafaUpload.Blocked(listOf(issue("EAFA_A60_UNCHANGED", blocking = true)))
            } else {
                base
            }
        val versioned = document.copy(header = document.header.copy(version = version))
        return EafaUpload.Ready(EafaXmlWriter.statement(versioned), null, emptyList())
    }

    companion object {
        const val BASE = "BASE"
        const val SELF_CHECK = "SELF_CHECK"
        const val CORRECTION = "CORRECTION"

        fun schema(document: NavDocument): DeclarationSchema =
            when (document) {
                NavDocument.VAT_DECLARATION -> DeclarationSchema.VAT_DECLARATION
                NavDocument.A60 -> DeclarationSchema.A60
            }
    }
}
