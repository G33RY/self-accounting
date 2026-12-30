package hu.gergoimre.selfaccounting.app.filing.internal.manual

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.core.atalany.QuarterResult
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.forintAmount
import hu.gergoimre.selfaccounting.core.money.toWholeThousandForint
import hu.gergoimre.selfaccounting.core.vat.A60Line
import hu.gergoimre.selfaccounting.core.vat.A60Sheet
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult

/** The rows of a filing guide, each as the owner types it into the form. */
object GuideRows {
    /** The '65 main-sheet rows the VAT engine produced, in the columns [Form2665] maps them to. */
    fun vat(vat: VatPeriodResult): List<GuideRow> {
        val cells = Form2665.ROWS.associateBy { it.code }
        return vat.rows.values.sortedBy { it.code }.flatMap { r ->
            val layout = cells[r.code]
            val label = Catalog.text("guide.vat.row.${r.code}")
            if (layout == null) {
                listOf(GuideRow(null, r.code, null, label, thousands(r.tax), GuideUnit.THOUSAND_HUF, null))
            } else {
                val sheet = "${Form2665.FORM_PART}-${layout.sheet}"
                listOfNotNull(
                    layout.base?.let {
                        GuideRow(
                            sheet,
                            r.code,
                            it.column,
                            label,
                            thousands(r.base),
                            GuideUnit.THOUSAND_HUF,
                            layout.prefill,
                        )
                    },
                    layout.tax?.let { GuideRow(sheet, r.code, it.column, label, thousands(r.tax), GuideUnit.THOUSAND_HUF, layout.prefill) },
                    layout.taxAlso?.let {
                        GuideRow(sheet, r.code, it.column, label, thousands(r.tax), GuideUnit.THOUSAND_HUF, layout.prefill)
                    },
                )
            }
        }
    }

    /** The '65 main part: the filing frequency (H/N/E), and the exempt-status box when it is ticked. */
    fun vatMain(
        frequency: String,
        exemptStatus: Boolean,
    ): List<GuideRow> =
        listOfNotNull(
            GuideRow(Form2665.FORM_PART, null, null, Catalog.text("guide.vat.main.frequency"), frequency, GuideUnit.TEXT, null),
            if (exemptStatus) {
                GuideRow(Form2665.FORM_PART, null, null, Catalog.text("guide.vat.main.exemptStatus"), "X", GuideUnit.TEXT, null)
            } else {
                null
            },
        )

    /** The A60 recapitulative statement's lines, on the sheets of form [a60Form]. */
    fun a60(
        a60Form: String,
        lines: List<A60Line>,
    ): List<GuideRow> =
        lines.map {
            GuideRow(
                "$a60Form-${it.sheet.code}",
                null,
                null,
                Catalog.text(
                    when (it.sheet) {
                        A60Sheet.GOODS_ACQUIRED -> "guide.a60.acquired"
                        A60Sheet.SERVICES_SUPPLIED -> "guide.a60.supplied"
                        A60Sheet.SERVICES_RECEIVED -> "guide.a60.received"
                    },
                    "euVatNumber" to it.euVatNumber,
                ),
                thousands(it.netHuf.toWholeThousandForint()),
                GuideUnit.THOUSAND_HUF,
                null,
            )
        }

    /** The 2658's EV sheets, one per month of the quarter. */
    fun contributionMonths(quarter: QuarterResult): List<GuideSection> =
        quarter.months.mapIndexed { i, m ->
            val sheet = "EV-0${i + 1}"

            fun row(
                row: String,
                value: Money,
            ) = GuideRow(sheet, row, "c", Catalog.text("guide.2658.row.$row"), forints(value), GuideUnit.HUF, null)
            GuideSection(
                Catalog.text("guide.2658.month", "sheet" to sheet, "month" to m.month),
                listOf(
                    // The engine uses one base for both: the month's share of the taxable income, or the minimum base.
                    row("1", m.base),
                    row("2", m.socialContributionTax),
                    row("5", m.socialContributionTax),
                    row("35", m.base),
                    row("36", m.socialSecurity),
                    row("38", m.socialSecurity),
                ),
            )
        }

    /** The 2658's quarter figures: the taxable income (NY 22) and the SZJA advance. */
    fun contributionQuarter(quarter: QuarterResult): List<GuideRow> =
        listOf(
            GuideRow("NY", "22", null, Catalog.text("guide.2658.row.22"), forints(quarter.quarterTaxable), GuideUnit.HUF, null),
            GuideRow(null, null, null, Catalog.text("guide.2658.advance"), forints(quarter.personalIncomeTaxAdvance), GuideUnit.HUF, null),
        )

    fun plain(
        key: String,
        value: Money,
    ) = GuideRow(null, null, null, Catalog.text(key), value.forintAmount().toPlainString(), GuideUnit.HUF, null)

    /** A '65 main-sheet figure as entered: whole thousand forints (2665 kitöltési útmutató). */
    private fun thousands(value: Money): String = value.amountInUnitsOf(Forint.THOUSAND).toPlainString()

    /** A 2658 figure as entered: whole forints; the engine already rounded it, so this never rounds. */
    private fun forints(value: Money): String = value.amountExact(0).toPlainString()
}
