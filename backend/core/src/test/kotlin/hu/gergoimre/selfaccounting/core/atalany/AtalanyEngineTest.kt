package hu.gergoimre.selfaccounting.core.atalany

import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.profile.InsuranceStatus
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.YearMonth

class AtalanyEngineTest {
    private val engine = AtalanyEngine(RuleBook.DEFAULT)

    private fun rev(
        date: String,
        amount: Long,
    ) = RevenueItem(d(date), huf(amount), bd("0.45"), "r-$date")

    @Test
    fun `NAV 100 example - the tax-free part is used up cumulatively, Q1 advance 18 855 and Q2 371 250`() {
        val result = engine.computeYear(profile(), 2026, listOf(rev("2026-02-15", 3_750_000), rev("2026-05-15", 4_500_000)))

        result.quarters[0].incomeCumulative shouldBe huf(2_062_500)
        result.quarters[0].quarterTaxable shouldBe huf(125_700)
        result.quarters[0].personalIncomeTaxAdvance shouldBe huf(18_855)
        result.quarters[1].personalIncomeTaxAdvance shouldBe huf(371_250)
    }

    @Test
    fun `Zappla second-job example - 6M revenue gives SZJA 204 480, TB 252 192, szocho 177 216 for the year`() {
        val revenue = listOf("2026-02-10", "2026-05-10", "2026-08-10", "2026-11-10").map { rev(it, 1_500_000) }
        val result = engine.computeYear(profile(), 2026, revenue)

        result.quarters.map { it.personalIncomeTaxAdvance } shouldBe listOf(huf(0), huf(0), huf(80_730), huf(123_750))
        result.quarters[2].months.map { it.base } shouldBe List(3) { huf(179_400) }
        result.quarters[2].socialSecurity shouldBe huf(99_567)
        result.quarters[2].socialContributionTax shouldBe huf(69_966)
        result.quarters.map { it.personalIncomeTaxAdvance }.sum(Forint.HUF) shouldBe huf(204_480)
        result.quarters.map { it.socialSecurity }.sum(Forint.HUF) shouldBe huf(252_192)
        result.quarters.map { it.socialContributionTax }.sum(Forint.HUF) shouldBe huf(177_216)
        result.isBlocked shouldBe false
    }

    @Test
    fun `a second-job sole trader below the tax-free part owes nothing but still gets every quarter to file`() {
        val result = engine.computeYear(profile(start = d("2026-06-01")), 2026, listOf(rev("2026-07-03", 500_000)))

        result.quarters.map { it.quarter.number } shouldBe listOf(2, 3, 4)
        result.quarters.all { it.personalIncomeTaxAdvance.isZero && it.socialSecurity.isZero } shouldBe true
        result.revenueLeftTaxFree shouldBe huf(3_021_454)
    }

    @Test
    fun `revenue cap is pro-rated by active days - June 1 start gives 22 710 970`() {
        engine.computeYear(profile(start = d("2026-06-01")), 2026, emptyList()).revenueCap shouldBe huf(22_710_970)
    }

    @Test
    fun `a main-job month owes contributions on the guaranteed minimum wage even with no income`() {
        val result =
            engine.computeYear(
                profile(insurance = listOf(Period(DateRange(d("2026-01-01"), null), InsuranceStatus.MAIN_JOB))),
                2026,
                emptyList(),
            )

        val january = result.quarters[0].months[0]
        january.base shouldBe huf(373_200)
        january.socialSecurity shouldBe huf(69_042)
        january.socialContributionTax shouldBe huf(48_516)
    }

    @Test
    fun `losing the second job on the 10th pro-rates the minimum at 1 per 30 for the remaining days`() {
        val insurance =
            listOf(
                Period(DateRange(d("2026-01-01"), d("2026-11-10")), InsuranceStatus.SECONDARY_JOB),
                Period(DateRange(d("2026-11-11"), null), InsuranceStatus.MAIN_JOB),
            )
        val q4 = engine.computeYear(profile(insurance = insurance), 2026, emptyList()).quarters[3]

        q4.months.map { it.month to it.minimumBase } shouldBe
            listOf(
                YearMonth.of(2026, 10) to huf(0),
                YearMonth.of(2026, 11) to huf(248_800),
                YearMonth.of(2026, 12) to huf(373_200),
            )
    }

    @Test
    fun `a day without a recorded insurance status blocks the computation instead of guessing`() {
        val insurance = listOf(Period(DateRange(d("2026-01-01"), d("2026-06-30")), InsuranceStatus.SECONDARY_JOB))
        val result = engine.computeYear(profile(insurance = insurance), 2026, emptyList())

        result.isBlocked shouldBe true
        result.issues.map { it.code } shouldContain "INSURANCE_MISSING"
        result.issues.forEach { it.hu() }
    }

    @Test
    fun `revenue above the pro-rated cap blocks the year`() {
        val result = engine.computeYear(profile(start = d("2026-06-01")), 2026, listOf(rev("2026-12-01", 23_000_000)))

        result.issues.map { it.code } shouldContain "REVENUE_CAP_EXCEEDED"
        result.issues.first { it.code == "REVENUE_CAP_EXCEEDED" }.hu() shouldContain "elveszik az átalányadózás"
    }

    @Test
    fun `2027 results say they rest on the provisional minimum wage`() {
        val result = engine.computeYear(profile(start = d("2026-06-01")), 2027, emptyList())

        result.provisionalInputs.any { it.startsWith("minimumWage") } shouldBe true
    }
}
