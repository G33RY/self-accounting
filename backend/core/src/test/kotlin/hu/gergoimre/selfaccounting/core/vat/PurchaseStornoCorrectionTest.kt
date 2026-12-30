package hu.gergoimre.selfaccounting.core.vat

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.rules.PurchaseStornoCorrection
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/** Áfa tv. 153/C. § (1) a): where a buyer adds back the VAT it deducted on a purchase later cancelled. */
class PurchaseStornoCorrectionTest {
    private val rule = PurchaseStornoCorrection("31", 15)

    @Test
    fun `a storno at the buyer's disposal on its issue date is corrected in the issue date's period`() {
        rule.correctionDay(issueDate = d("2026-02-03"), availableOn = d("2026-02-03")) shouldBe d("2026-02-03")
    }

    @Test
    fun `a storno that reaches the buyer later is corrected no later than the 15th of the month after its issue`() {
        rule.correctionDay(issueDate = d("2026-02-03"), availableOn = d("2026-03-20")) shouldBe d("2026-03-15")
    }

    @Test
    fun `deducted VAT added back is a payable-increasing item on row 31, in row 36 and the balance`() {
        val february = DateRange(d("2026-02-01"), d("2026-02-28"))
        val reversal =
            VatLine(
                "storno:1/1",
                d("2026-02-03"),
                VatTreatment.DOMESTIC_PURCHASE,
                huf(100_000),
                bd("0.27"),
                huf(27_000),
                kind = VatLineKind.DEDUCTION_REVERSAL,
            )

        val result = VatEngine(RuleBook.DEFAULT).computePeriod(profile(start = d("2026-01-01")), february, listOf(reversal))

        result.row("31").tax shouldBe huf(27_000)
        result.row("31").base shouldBe huf(0)
        result.row("66").tax shouldBe huf(0)
        result.row("36").tax shouldBe huf(27_000)
        result.payable shouldBe huf(27_000)
    }

    @Test
    fun `the engine adds deducted VAT back on the row every year's rule book names`() {
        val reversal =
            VatLine(
                "storno:1/1",
                d("2026-02-03"),
                VatTreatment.DOMESTIC_PURCHASE,
                huf(100_000),
                bd("0.27"),
                huf(27_000),
                kind = VatLineKind.DEDUCTION_REVERSAL,
            )
        val result =
            VatEngine(RuleBook.DEFAULT).computePeriod(
                profile(start = d("2026-01-01")),
                DateRange(d("2026-02-01"), d("2026-02-28")),
                listOf(reversal),
            )

        for (year in RuleBook.DEFAULT.taxYears) {
            result
                .row(
                    RuleBook.DEFAULT
                        .forYear(year)
                        .purchaseStornoCorrection.value.row,
                ).tax shouldBe huf(27_000)
        }
    }
}
