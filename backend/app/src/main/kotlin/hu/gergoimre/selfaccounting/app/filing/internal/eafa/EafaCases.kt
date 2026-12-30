package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import java.math.BigDecimal

/**
 * How one kind of line is coded in the eÁFA analytics and which return rows its positions fill: the
 * table "Esetek" of docs/eafa-m2m.md, the one place this mapping lives. A position fills [payableRow]
 * (PAYABLE), [deductibleRow] (DEDUCTIBLE) or every row of [otherRows] (OTHER, base only).
 */
internal data class EafaCoding(
    val standardTaxCode: String,
    val payableRow: String? = null,
    val deductibleRow: String? = null,
    val otherRows: List<String> = emptyList(),
    /** The line has a DEDUCTIBLE position; KL V00 has one with 0 tax and no row. */
    val deductiblePosition: Boolean = deductibleRow != null,
)

internal object EafaCases {
    private val STANDARD_RATE = BigDecimal("0.27")

    private val DOMESTIC_SALE = EafaCoding("MP07", payableRow = "07")
    private val EU_SERVICE_SALE = EafaCoding("DH91 DH92", otherRows = listOf("91", "92"))
    private val EU_SERVICE_PURCHASE = EafaCoding("MP18 MD67", payableRow = "18", deductibleRow = "67")
    private val NON_EU_SERVICE_PURCHASE = EafaCoding("MP27 MD67", payableRow = "27", deductibleRow = "67")
    private val DOMESTIC_PURCHASE = EafaCoding("MD66", deductibleRow = "66")

    // Spec 2.4 codes a 27% acquisition (of a car) "MP14 MD69"; MPnn and MDnn are rows nn (eVAT Readme).
    private val EU_GOODS_PURCHASE = EafaCoding("MP14 MD69", payableRow = "14", deductibleRow = "69")
    private val NOT_DEDUCTIBLE = EafaCoding("KL V00", deductiblePosition = true)

    /** The return rows a coded analytics line can fill; the totals 36, 76 and 82–86 come from the summary. */
    val CODED_ROWS = setOf("07", "14", "18", "27", "66", "67", "69", "91", "92")
    val TOTAL_ROWS = setOf("36", "76", "82", "83", "84", "86")

    /**
     * The coding of [line], or null when the table has no row for it (another rate, a sale outside the
     * EU, an unsupported case, a fully non-deductible purchase). [hasDomesticTaxNumber]: the partner is
     * a Hungarian taxpayer; a purchase without VAT from anyone else is left out of the analytics (spec p. 67).
     */
    fun coding(
        line: VatLine,
        hasDomesticTaxNumber: Boolean,
    ): Coded =
        when (line.treatment) {
            VatTreatment.DOMESTIC_SALE -> standardRate(line, DOMESTIC_SALE)

            VatTreatment.EU_B2B_SERVICE_SALE -> Coded.As(EU_SERVICE_SALE)

            VatTreatment.EU_SERVICE_PURCHASE -> standardRate(line, EU_SERVICE_PURCHASE)

            VatTreatment.NON_EU_SERVICE_PURCHASE -> standardRate(line, NON_EU_SERVICE_PURCHASE)

            // A share of 0 would put the base in row 66 with no tax; the table codes such a line KL V00, outside row 66.
            VatTreatment.DOMESTIC_PURCHASE -> if (line.deductibleShare.signum() == 0) Coded.NoRow else standardRate(line, DOMESTIC_PURCHASE)

            VatTreatment.NO_VAT_PURCHASE -> if (hasDomesticTaxNumber) Coded.As(NOT_DEDUCTIBLE) else Coded.Omitted

            VatTreatment.EU_GOODS_PURCHASE -> standardRate(line, EU_GOODS_PURCHASE)

            // MD70 (customs-assessed import VAT) needs the customs decision's partner data, which the spec
            // does not describe for a decision; it is filed by hand with the guide.
            VatTreatment.IMPORT_VAT -> Coded.NoRow

            VatTreatment.NON_EU_SERVICE_SALE, VatTreatment.UNSUPPORTED -> Coded.NoRow
        }

    private fun standardRate(
        line: VatLine,
        coding: EafaCoding,
    ): Coded = if (line.rate.compareTo(STANDARD_RATE) == 0) Coded.As(coding) else Coded.NoRow

    sealed interface Coded {
        data class As(
            val coding: EafaCoding,
        ) : Coded

        /** Left out of the analytics on purpose. */
        data object Omitted : Coded

        data object NoRow : Coded
    }
}
