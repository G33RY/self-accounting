package hu.gergoimre.selfaccounting.app.filing.internal.manual

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.filing.api.Filing
import hu.gergoimre.selfaccounting.app.filing.api.FilingError
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.filing.api.HipaSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.QuarterSnapshot
import hu.gergoimre.selfaccounting.app.filing.api.VatResultSnapshot
import hu.gergoimre.selfaccounting.app.filing.internal.FilingCalculator
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.HuTaxNumberFormat
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.asError
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.settings.api.OwnTaxNumber
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.QuarterResult
import hu.gergoimre.selfaccounting.core.hipa.HipaResult
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import hu.gergoimre.selfaccounting.core.money.toWholeThousandForint
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.rules.AnykTemplate
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

enum class GuideUnit { THOUSAND_HUF, HUF, TEXT }

@Schema(description = "One value to type into the form")
data class GuideRow(
    @field:Schema(description = "The sheet, e.g. 2665A-01-01, EV-01; null where the form's layout is not mapped") val sheet: String?,
    @field:Schema(description = "The row number as printed; null where the form's row is not mapped") val row: String?,
    @field:Schema(description = "The column letter as printed (b, c); null for a single-value row") val column: String?,
    val label: Text,
    @field:Schema(description = "The value exactly as to type it (thousand forints as a whole number for the VAT return)") val value:
        String,
    val unit: GuideUnit,
    @field:Schema(
        description = "VAT return only: whether eÁFA pre-fills it from Online Számla, it must be entered by hand, or eÁFA computes it",
    ) val prefill: Form2665.Prefill?,
)

data class GuideSection(
    val title: Text,
    val rows: List<GuideRow>,
)

@Schema(description = "An invoice the return used that NAV's Online Számla does not have, so eÁFA cannot pre-fill it")
data class GuideInvoice(
    val id: InvoiceId,
    val invoiceNumber: String?,
    val partnerName: String?,
    val link: String,
)

@Schema(description = "Whether an importable ÁNYK XML is offered, and why not when it is not")
data class XmlExport(
    val available: Boolean,
    val url: String?,
    val template: AnykTemplate?,
    val reason: Text?,
)

@Schema(description = "How to file an approved return by hand, with every value to type")
data class FilingGuide(
    val filingId: FilingId?,
    @field:Schema(
        description = "The NAV form, e.g. 2665, 2658, 26HIPAK, 26SZJA; null when the year has no rule book (see issues)",
    ) val form: String?,
    @field:Schema(description = "Where to file it: eÁFA, ÁNYK, ONYA or e-SZJA") val surface: Text,
    val steps: List<Text>,
    val sections: List<GuideSection>,
    val invoicesNotInOnlineSzamla: List<GuideInvoice>,
    val xml: XmlExport,
    @field:Schema(description = "What limits the guide: unmapped rows, unpublished forms, a changed template") val notes: List<Text>,
    val issues: List<Issue>,
)

/** An ÁNYK XML ready to download. */
data class AnykXml(
    val fileName: String,
    val xml: String,
)

/**
 * Guides for filing by hand (no NAV M2M): where to file, each value with its row where the form's
 * layout is known, and for the VAT return an importable ÁNYK XML. Every value is read from the
 * approved version's stored result, so the guide shows exactly what was approved.
 *
 * Row references come only from NAV's own documents: the 2665 field-id table, and the 2658 template's
 * row texts. A value whose row is not documented is listed by name without a row.
 */
@Service
class FilingGuides(
    private val filings: FilingService,
    private val calculator: FilingCalculator,
    private val profiles: ProfileService,
    private val ruleBook: RuleBook,
    private val invoices: Invoices,
    private val props: AppProperties,
    private val ownTaxNumber: OwnTaxNumber,
    private val json: Json,
) {
    fun forFiling(id: FilingId): FilingGuide {
        val filing = approved(id)
        return when (filing.kind) {
            FilingKind.VAT_RETURN -> vat(filing)
            FilingKind.CONTRIBUTIONS_2658 -> contributions(filing)
            FilingKind.HIPA -> hipa(filing)
        }
    }

    fun anykXml(id: FilingId): AnykXml {
        val filing = approved(id)
        if (filing.kind != FilingKind.VAT_RETURN) throw noFieldIds(form(filing)).asError(HttpStatus.CONFLICT.value())
        val vat = vatResult(filing)
        val refusal = xmlRefusal(filing, vat)
        if (refusal != null) throw refusal.asError(HttpStatus.CONFLICT.value())
        return AnykXml(
            "${Form2665.FORM_PART}-${filing.periodStart}-v${filing.version}.xml",
            AnykXmlWriter.vat(
                filing.periodStart,
                filing.periodEnd,
                vat,
                frequency(filing),
                digits(ownTaxNumber.get().orEmpty()),
                props.ownerTaxId.filter(Char::isDigit),
            ),
        )
    }

    fun annualIncomeTax(year: Int): FilingGuide {
        val profile = profiles.current()?.profile ?: throw FilingError.PROFILE_MISSING.exception()
        val annual = calculator.annualIncomeTax(profile, year)
        val figures = annual.figures ?: return blockedAnnualIncomeTax(year, annual.issues)
        val result = figures.year
        val form = figures.form
        val q4 = result.quarters.maxByOrNull { it.quarter.number }
        val rows =
            listOfNotNull(
                GuideRows.plain("guide.szja.revenue", result.revenueTotal),
                q4?.let { GuideRows.plain("guide.szja.income", it.incomeCumulative) },
                q4?.let { GuideRows.plain("guide.szja.taxable", it.taxableCumulative) },
                GuideRows.plain("guide.szja.advances", result.quarters.map { it.personalIncomeTaxAdvance }.sum(Forint.HUF)),
            )
        return FilingGuide(
            filingId = null,
            form = form,
            surface = Catalog.text("guide.surface.eSzja"),
            steps =
                listOf(
                    Catalog.text("guide.szja.step.open", "year" to year),
                    Catalog.text("guide.szja.step.compare"),
                    Catalog.text("guide.step.markDone"),
                ),
            sections = listOf(GuideSection(Catalog.text("guide.szja.section", "year" to year), rows)),
            invoicesNotInOnlineSzamla = emptyList(),
            xml = XmlExport(false, null, null, noFieldIds(form)),
            notes = listOf(Catalog.text("guide.szja.note.rows", "form" to form)),
            issues = annual.issues,
        )
    }

    /** No figures and no form to name: where the return is filed, why nothing is shown and when it will be. */
    private fun blockedAnnualIncomeTax(
        year: Int,
        issues: List<Issue>,
    ) = FilingGuide(
        filingId = null,
        form = null,
        surface = Catalog.text("guide.surface.eSzja"),
        steps = listOf(Catalog.text("guide.szja.step.rulesMissing", "year" to year)),
        sections = emptyList(),
        invoicesNotInOnlineSzamla = emptyList(),
        xml = XmlExport(false, null, null, null),
        notes = emptyList(),
        issues = issues,
    )

    private fun approved(id: FilingId): Filing {
        val filing = filings.get(id)
        if (filing.state !in
            GUIDED
        ) {
            throw FilingError.GUIDE_BEFORE_APPROVAL.exception(filing.labelParams("state" to filing.state))
        }
        return filing
    }

    private fun vat(filing: Filing): FilingGuide {
        val vat = vatResult(filing)
        val form = form(filing)
        val a60 =
            GuideRows.a60(
                ruleBook
                    .forYear(filing.periodStart.year)
                    .forms.value.recapitulativeStatement,
                vat.a60,
            )
        val notInNav = notInOnlineSzamla(filing)
        val refusal = xmlRefusal(filing, vat)
        val template = ruleBook.forYear(filing.periodStart.year).anykTemplates[form]?.value
        val steps =
            buildList {
                add(Catalog.text("guide.vat.step.open", filing.labelParams()))
                add(Catalog.text("guide.vat.step.compare"))
                if (notInNav.isNotEmpty()) add(Catalog.text("guide.vat.step.addByHand", "count" to notInNav.size))
                if (refusal == null) add(Catalog.text("guide.vat.step.anyk", "form" to form, "version" to Form2665.TEMPLATE.version))
                if (vat.a60Required) add(Catalog.text("guide.vat.step.a60"))
                add(Catalog.text("guide.step.markSubmitted"))
            }
        return FilingGuide(
            filingId = filing.id,
            form = form,
            surface = Catalog.text("guide.surface.eAfa"),
            steps = steps,
            sections =
                listOfNotNull(
                    GuideSection(Catalog.text("guide.section.main"), GuideRows.vatMain(frequency(filing), vat.exemptStatusBox)),
                    GuideSection(Catalog.text("guide.section.rows", "form" to form), GuideRows.vat(vat)),
                    if (a60.isEmpty()) null else GuideSection(Catalog.text("guide.section.a60"), a60),
                ),
            invoicesNotInOnlineSzamla = notInNav,
            xml =
                if (refusal == null) {
                    XmlExport(true, "/api/v1/filings/${filing.id}/anyk-xml", template, null)
                } else {
                    XmlExport(false, null, template, refusal)
                },
            notes =
                listOfNotNull(
                    Catalog.text("guide.vat.note.prefill"),
                    if (vat.a60Required) Catalog.text("guide.a60.note.noXml") else null,
                ),
            issues = listOfNotNull(templateChanged(filing)),
        )
    }

    /** The return's invoices NAV does not hold: eÁFA does not pre-fill them, so the owner adds them by hand. */
    private fun notInOnlineSzamla(filing: Filing): List<GuideInvoice> =
        invoices.findAll(filing.inputInvoiceIds).filter { it.navValues == null }.map {
            GuideInvoice(
                it.id,
                it.invoiceNumber,
                it.supplierName ?: it.customerName,
                "${props.publicUrl.trimEnd('/')}/documents/invoice/${it.id}",
            )
        }

    private fun contributions(filing: Filing): FilingGuide {
        val quarter =
            filing.result["quarter"]?.let { json.mapper.convertValue(it, QuarterSnapshot::class.java).toEngine() }
                ?: throw FilingError.NO_RESULT.exception(filing.labelParams())
        val form = form(filing)
        return FilingGuide(
            filingId = filing.id,
            form = form,
            surface = Catalog.text("guide.surface.onya"),
            steps =
                listOf(
                    Catalog.text("guide.onya.step.open", listOf("form" to form) + filing.labelParams()),
                    Catalog.text("guide.onya.step.enter"),
                    Catalog.text("guide.step.markSubmitted"),
                ),
            sections =
                listOf(GuideSection(Catalog.text("guide.2658.quarter"), GuideRows.contributionQuarter(quarter))) +
                    GuideRows.contributionMonths(quarter),
            invoicesNotInOnlineSzamla = emptyList(),
            xml = XmlExport(false, null, null, noFieldIds(form)),
            notes = listOf(Catalog.text("guide.2658.note.rows", "form" to form)),
            issues = emptyList(),
        )
    }

    private fun hipa(filing: Filing): FilingGuide {
        val hipa =
            filing.result["hipa"]?.let { json.mapper.convertValue(it, HipaSnapshot::class.java).toEngine() }
                ?: throw FilingError.NO_RESULT.exception(filing.labelParams())
        val form = form(filing)
        val rows =
            listOfNotNull(
                GuideRows.plain(
                    "guide.hipa.revenue",
                    Forint.of((filing.result["revenueTotal"] as? Number)?.let { BigDecimal(it.toString()) } ?: BigDecimal.ZERO),
                ),
                GuideRows.plain("guide.hipa.base", hipa.base),
                GuideRows.plain("guide.hipa.tax", hipa.tax),
                GuideRows.plain("guide.hipa.advancePaid", hipa.advancePaid),
                GuideRows.plain("guide.hipa.payable", hipa.payable),
                hipa.nextYearAdvance?.let { GuideRows.plain("guide.hipa.nextYearAdvance", it) },
            )
        return FilingGuide(
            filingId = filing.id,
            form = form,
            surface = Catalog.text("guide.surface.onya"),
            steps =
                listOf(
                    Catalog.text("guide.onya.step.open", listOf("form" to form) + filing.labelParams()),
                    Catalog.text("guide.hipa.step.method"),
                    Catalog.text("guide.step.markSubmitted"),
                ),
            sections = listOf(GuideSection(Catalog.text("guide.hipa.section", "year" to hipa.year), rows)),
            invoicesNotInOnlineSzamla = emptyList(),
            xml = XmlExport(false, null, null, noFieldIds(form)),
            notes = listOf(Catalog.text("guide.hipa.note.rows", "form" to form)),
            issues = emptyList(),
        )
    }

    private fun vatResult(filing: Filing): VatPeriodResult =
        filing.result["vat"]?.let { json.mapper.convertValue(it, VatResultSnapshot::class.java).toEngine() }
            ?: throw FilingError.NO_RESULT.exception(filing.labelParams())

    private fun form(filing: Filing): String {
        val forms = ruleBook.forYear(filing.periodStart.year).forms.value
        return when (filing.kind) {
            FilingKind.VAT_RETURN -> forms.vatReturn
            FilingKind.CONTRIBUTIONS_2658 -> forms.contributionsReturn
            FilingKind.HIPA -> forms.localBusinessTax
        }
    }

    private fun frequency(filing: Filing): String =
        when (profiles.current()?.profile?.vatFrequencyOn(filing.periodStart)) {
            VatFilingFrequency.MONTHLY -> "H"
            VatFilingFrequency.QUARTERLY -> "N"
            VatFilingFrequency.ANNUAL -> "E"
            null -> throw FilingError.VAT_FREQUENCY_UNKNOWN.exception(filing.labelParams())
        }

    /** Why no XML can be offered for this VAT return; null when one can. */
    private fun xmlRefusal(
        filing: Filing,
        vat: VatPeriodResult,
    ): Text? {
        val form = form(filing)
        val inForce = ruleBook.forYear(filing.periodStart.year).anykTemplates[form]
        val changed = Form2665.templateChanged(inForce?.value)
        return when {
            inForce == null -> {
                Catalog.text("guide.xml.noTemplate", "form" to form)
            }

            changed != null -> {
                changed.asText()
            }

            filing.revisesFilingId != null -> {
                Catalog.text("guide.xml.selfRevision")
            }

            digits(ownTaxNumber.get().orEmpty()).length != HuTaxNumberFormat.DIGITS -> {
                Catalog.text("guide.xml.taxNumber")
            }

            else -> {
                vat.rows.keys.firstOrNull { code -> Form2665.ROWS.none { it.code == code } }?.let {
                    Catalog.text(
                        "guide.xml.unmappedRow",
                        "row" to it,
                    )
                }
            }
        }
    }

    private fun templateChanged(filing: Filing): Issue? =
        Form2665.templateChanged(ruleBook.forYear(filing.periodStart.year).anykTemplates[form(filing)]?.value)

    private fun noFieldIds(form: String) = Catalog.text("guide.xml.noFieldIds", "form" to form)

    private fun digits(s: String) = s.filter(Char::isDigit)

    companion object {
        private val GUIDED = setOf(FilingState.APPROVED, FilingState.SUBMITTED, FilingState.ACCEPTED)
        internal val COMPACT_DATE: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE
    }
}
