package hu.gergoimre.selfaccounting.app.filing.internal.manual

import hu.gergoimre.selfaccounting.app.platform.i18n.issue
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.rules.AnykTemplate
import java.time.LocalDate

/**
 * The 2665 VAT return as the app fills it: each row the VAT engine produces, its sheet, and the
 * ÁNYK field id (eazon) of each column it fills. One table serves both the guide and the XML, so they
 * cannot disagree.
 *
 * Field ids: NAV's `2665_mezoazonositok.xlsx` (2026.01.01), checked against the template
 * `NAV_2665_2_0.tem.enyk` (v2.0, 2026.08.26) and the 2665A form; rows 12–14, 69 and 70 were read from
 * the same workbook on 2026-12-30. Column b is the tax base, c the tax;
 * on rows 82–86 column b holds the original amount of a self-revision only, so a base return fills c.
 */
object Form2665 {
    /** The template these ids were taken from; an export is refused when the rule book names another. */
    val TEMPLATE =
        AnykTemplate("2665", "NAV_2665_2_0.tem.enyk", "2.0", LocalDate.of(2026, 8, 26), "2665_mezoazonositok.xlsx (NAV, 2026.01.01)")

    /**
     * A blocking issue when the rule book names a 2665 template other than [TEMPLATE]: NAV may have
     * moved or renamed field ids, so they must be compared with the new template before an XML is
     * offered again. Null when [inForce] is this template or there is none (no XML then either).
     */
    fun templateChanged(inForce: AnykTemplate?): Issue? {
        if (inForce == null || inForce == TEMPLATE) return null
        return issue(
            "ANYK_TEMPLATE_CHANGED",
            blocking = true,
            "form" to inForce.form,
            "version" to inForce.version,
            "published" to inForce.published,
            "builtFor" to TEMPLATE.version,
            "builtForPublished" to TEMPLATE.published,
        )
    }

    /** A row's code is zero-padded to this many digits in its field ids. */
    private const val ROW_CODE_DIGITS = 4

    /** The main part of the batch form, as `nyomtatvanyazonosito`. */
    const val FORM_PART = "2665A"

    /** How eÁFA treats a row: pre-filled from Online Számla, entered by hand, or computed from other rows. */
    enum class Prefill { FROM_ONLINE_SZAMLA, BY_HAND, COMPUTED }

    data class Cell(
        val column: String,
        val eazon: String,
    )

    /**
     * [base] and [tax] are the cells the engine's base and tax go to; null where the row has no such
     * column the app fills. [taxAlso] is a second cell the same tax is written to.
     */
    data class Row(
        val code: String,
        val sheet: String,
        val base: Cell?,
        val tax: Cell?,
        val prefill: Prefill,
        val taxAlso: Cell? = null,
    )

    private fun row(
        code: String,
        sheet: String,
        page: String,
        block: Char,
        prefill: Prefill,
        base: Boolean = true,
        tax: Boolean = true,
    ) = Row(
        code,
        sheet,
        if (base) Cell("b", "${page}0001$block${code.padStart(ROW_CODE_DIGITS, '0')}BA") else null,
        if (tax) Cell("c", "${page}0001$block${code.padStart(ROW_CODE_DIGITS, '0')}CA") else null,
        prefill,
    )

    /** In form order. */
    val ROWS: List<Row> =
        listOf(
            row("05", "01-01", "0B", 'C', Prefill.FROM_ONLINE_SZAMLA),
            row("06", "01-01", "0B", 'C', Prefill.FROM_ONLINE_SZAMLA),
            row("07", "01-01", "0B", 'C', Prefill.FROM_ONLINE_SZAMLA),
            // Goods acquired from another member state, by rate (5, 18, 27%; NAV eÁFA codes MP12–MP14): the
            // foreign supplier reports nothing to Online Számla.
            row("12", "01-01", "0B", 'C', Prefill.BY_HAND),
            row("13", "01-01", "0B", 'C', Prefill.BY_HAND),
            row("14", "01-01", "0B", 'C', Prefill.BY_HAND),
            // Services bought from abroad: the foreign supplier reports nothing to Online Számla.
            row("18", "01-01", "0B", 'C', Prefill.BY_HAND),
            row("27", "01-01", "0B", 'C', Prefill.BY_HAND),
            // Deducted VAT a storno takes back (Áfa tv. 153/C. § (1)); the guide (2026, p.60) names column c
            // and the "számlakorrekcióval érintett adó" field ("a"), which holds all of it here, and no base.
            row("31", "01-01", "0B", 'C', Prefill.BY_HAND, base = false).copy(taxAlso = Cell("a", "0B0001C0031AA")),
            // The owner's Áfa tv. 135–136. § correction owed back, with its base (the guide, 35. sor).
            row("35", "01-01", "0B", 'C', Prefill.BY_HAND),
            row("36", "01-01", "0B", 'C', Prefill.COMPUTED),
            row("64", "01-02", "0C", 'C', Prefill.FROM_ONLINE_SZAMLA),
            row("65", "01-02", "0C", 'C', Prefill.FROM_ONLINE_SZAMLA),
            row("66", "01-02", "0C", 'C', Prefill.FROM_ONLINE_SZAMLA),
            row("67", "01-02", "0C", 'C', Prefill.BY_HAND),
            // The deductible VAT of goods acquired from another member state, and import VAT paid on a customs
            // decision. Row 70's "a" field is import VAT assigned by another importer (sheet 2665A-03): not filled.
            row("69", "01-02", "0C", 'C', Prefill.BY_HAND),
            row("70", "01-02", "0C", 'C', Prefill.BY_HAND),
            // The owner's extra deduction on a capital asset, without a base (the guide, 75. sor).
            row("75", "01-03", "0D", 'C', Prefill.BY_HAND, base = false),
            row("76", "01-03", "0D", 'C', Prefill.COMPUTED),
            // Of row 76, the VAT deducted on purchases marked as a capital asset, with its base (the guide, 77. sor).
            row("77", "01-03", "0D", 'C', Prefill.BY_HAND),
            row("82", "01-03", "0D", 'D', Prefill.COMPUTED, base = false),
            row("83", "01-03", "0D", 'D', Prefill.COMPUTED, base = false),
            row("84", "01-03", "0D", 'D', Prefill.COMPUTED, base = false),
            row("86", "01-03", "0D", 'D', Prefill.COMPUTED, base = false),
            row("91", "01-03", "0D", 'E', Prefill.FROM_ONLINE_SZAMLA, tax = false),
            row("92", "01-03", "0D", 'E', Prefill.FROM_ONLINE_SZAMLA, tax = false),
        )

    // Main sheet (2665A főlap).
    const val TAX_NUMBER = "0A0001E001A"
    const val TAX_ID = "0A0001E002A"
    const val PERIOD_START = "0A0001F001A"
    const val PERIOD_END = "0A0001F002A"

    /** Bevallás gyakorisága: H (monthly), N (quarterly), E (yearly), per the 2665 kitöltési útmutató. */
    const val FREQUENCY = "0A0001F006A"

    /** "Mentes státusz mellett adókötelezettsége keletkezett": an AAM taxpayer filing because of reverse charge or EU trade. */
    const val EXEMPT_STATUS = "0A0001H002A"
}
