package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.hu
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/**
 * A period-billed invoice with no period of its own whose lines print theirs. The invoice as a whole
 * decides, never a line: when its lines bill different periods, the owner decided "use the invoice's
 * issue date instead of the billed span", after their own value and a supply date printed on the
 * invoice; lines that all bill one period keep the Áfa tv. 58. § period rule. Every invoice here is
 * invented: a plan upgrade billing the new plan for a month and crediting the old plan's unused days,
 * issued on 20 November 2026.
 */
class LinePeriodSupplyDatesTest {
    private val pro = BillingPeriod(d("2026-11-20"), d("2026-12-20"))
    private val unusedBasic = BillingPeriod(d("2026-11-20"), d("2026-12-04"))

    private val upgrade =
        SupplyTerms(
            number = "EP-1120",
            direction = InvoiceDirection.INBOUND,
            partnerCountry = "IE",
            issueDate = d("2026-11-20"),
            printedSupplyDate = null,
            paymentDueDate = d("2026-12-05"),
            billingKind = BillingKind.PERIODIC,
            billingPeriod = null,
            paidDate = null,
            ownerDate = null,
            linePeriods = listOf(pro, unusedBasic),
        )

    private fun determined(terms: SupplyTerms) = SupplyDates.determine(terms).shouldBeInstanceOf<SupplyDate.Determined>()

    @Test
    fun `lines billing different periods give the whole invoice its issue date, as the owner decided`() {
        val supply = determined(upgrade)

        supply.date shouldBe d("2026-11-20")
        supply.rule shouldBe SupplyDateRule.LINE_PERIODS_ISSUE_DATE
        supply.periodic shouldBe true
        supply.prepayment shouldBe false
        supply.basis.english shouldBe
            "2026-11-20: its lines bill different periods, so the whole invoice takes its issue date (owner's decision)"
        supply.basis.hu() shouldBe
            "2026-11-20: a számla sorai különböző időszakokat számláznak, ezért az egész számla a kiállítás napját kapja " +
            "(a tulajdonos döntése)"
    }

    @Test
    fun `a supply date printed on the invoice wins over its issue date`() {
        val supply = determined(upgrade.copy(printedSupplyDate = d("2026-11-22")))

        supply.date shouldBe d("2026-11-22")
        supply.rule shouldBe SupplyDateRule.LINE_PERIODS_PRINTED
        supply.basis.english shouldBe
            "2026-11-22: its lines bill different periods, so the whole invoice takes the supply date printed on it " +
            "(owner's decision)"
        supply.basis.hu() shouldBe
            "2026-11-22: a számla sorai különböző időszakokat számláznak, ezért az egész számla a rajta feltüntetett teljesítési " +
            "napot kapja (a tulajdonos döntése)"
    }

    @Test
    fun `the owner's own supply date wins over the printed one and the issue date`() {
        val supply = determined(upgrade.copy(printedSupplyDate = d("2026-11-22"), ownerDate = d("2026-11-25")))

        supply.date shouldBe d("2026-11-25")
        supply.rule shouldBe SupplyDateRule.OWNER
    }

    @Test
    fun `a line printing no period beside one that does bills a different period`() {
        determined(upgrade.copy(linePeriods = listOf(pro, null))).rule shouldBe SupplyDateRule.LINE_PERIODS_ISSUE_DATE
    }

    @Test
    fun `lines that all bill one period keep the 58 § period rule on it`() {
        // 20 November – 20 December, issued 20 November and due 5 December: before the period ends, so (1a) a).
        val supply = determined(upgrade.copy(linePeriods = listOf(pro, pro)))

        supply.date shouldBe d("2026-11-20")
        supply.rule shouldBe SupplyDateRule.PERIOD_ISSUE_DATE
        supply.basis.english shouldBe
            "2026-11-20: the issue date, as the invoice was issued and fell due before the period billed " +
            "(2026-11-20 – 2026-12-20) ended (VAT Act § 58 (1a) a))"
    }

    @Test
    fun `the period printed for the whole invoice keeps the 58 § period rule, whatever its lines bill`() {
        determined(upgrade.copy(billingPeriod = BillingPeriod(d("2026-11-01"), d("2026-11-15")))).rule shouldBe
            SupplyDateRule.PERIOD_DUE_DATE
    }

    @Test
    fun `an invoice whose lines print no period waits for its period as before`() {
        val waiting = SupplyDates.determine(upgrade.copy(linePeriods = listOf(null, null))).shouldBeInstanceOf<SupplyDate.Undetermined>()

        waiting.issue.key shouldBe "SUPPLY_DATE_UNKNOWN.period"
        waiting.gap shouldBe SupplyDateGap.PERIOD
    }

    @Test
    fun `a periodic invoice without any period, on the invoice or its lines, is flagged as before`() {
        SupplyDates
            .determine(upgrade.copy(linePeriods = emptyList()))
            .shouldBeInstanceOf<SupplyDate.Undetermined>()
            .issue.key shouldBe
            "SUPPLY_DATE_UNKNOWN.period"
    }
}
