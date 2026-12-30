package hu.gergoimre.selfaccounting.app.filing.manual

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.app.filing.internal.manual.Form2665
import hu.gergoimre.selfaccounting.app.filing.internal.manual.GuideRows
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.VatPeriodResult
import hu.gergoimre.selfaccounting.core.vat.VatReturnRow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.LocalDate

class GuideRowsTest {
    private val november = DateRange(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"))

    private fun thousands(value: Long) = Money.ofUnits(value.toBigDecimal(), Forint.THOUSAND, Forint.HUF)

    /**
     * The 2665 guide (2026) asks for the base and the tax of rows 12–14 and 69 ("az adó összegét és annak
     * adóalapját"), and row 70 has both columns too: a guide listing only the tax leaves the owner a
     * column short when filing by hand.
     */
    @Test
    fun `the filing guide lists EU goods and import VAT rows on their sheet with base and tax`() {
        val vat =
            VatPeriodResult(
                period = november,
                vatStatus = VatStatus.STANDARD,
                rows =
                    listOf("14" to (100L to 27L), "69" to (100L to 27L), "70" to (40L to 11L))
                        .associate { (code, amounts) -> code to VatReturnRow(code, thousands(amounts.first), thousands(amounts.second)) },
                a60 = emptyList(),
                payable = thousands(0),
                carryForward = thousands(11),
                returnRequired = true,
                a60Required = true,
                exemptStatusBox = false,
                issues = emptyList(),
            )

        GuideRows.vat(vat).map { listOf(it.sheet, it.row, it.column, it.value, it.prefill) } shouldBe
            listOf(
                listOf("2665A-01-01", "14", "b", "100", Form2665.Prefill.BY_HAND),
                listOf("2665A-01-01", "14", "c", "27", Form2665.Prefill.BY_HAND),
                listOf("2665A-01-02", "69", "b", "100", Form2665.Prefill.BY_HAND),
                listOf("2665A-01-02", "69", "c", "27", Form2665.Prefill.BY_HAND),
                listOf("2665A-01-02", "70", "b", "40", Form2665.Prefill.BY_HAND),
                listOf("2665A-01-02", "70", "c", "11", Form2665.Prefill.BY_HAND),
            )
    }
}
