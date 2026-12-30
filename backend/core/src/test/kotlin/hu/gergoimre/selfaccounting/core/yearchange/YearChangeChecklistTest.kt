package hu.gergoimre.selfaccounting.core.yearchange

import hu.gergoimre.selfaccounting.core.Fixtures.always
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class YearChangeChecklistTest {
    private val builder = YearChangeChecklistBuilder(RuleBook.DEFAULT)
    private val owner = profile(start = d("2026-06-01"))

    @Test
    fun `2027 for the June 2026 starter - provisional figures need action, VAT stays monthly, HIPA band holds`() {
        val list =
            builder.build(
                owner,
                2027,
                d("2026-12-27"),
                YearChangeInput(previousYearRevenue = huf(5_000_000), previousYearDomesticSupplies = huf(2_000_000)),
            )

        list.check("RULE_BOOK_PRESENT").status shouldBe CheckStatus.OK
        list.check("MINIMUM_WAGE_CONFIRMED").status shouldBe CheckStatus.ACTION
        list.check("WORK_CALENDAR_CONFIRMED").status shouldBe CheckStatus.ACTION
        list.check("COST_RATIOS_CONFIRMED").status shouldBe CheckStatus.OK
        list.check("OTHER_RULES_CONFIRMED").message.english shouldContain "forms"
        list.check("PROFILE_COVERS_YEAR").status shouldBe CheckStatus.OK
        list.check("VAT_FREQUENCY").let {
            it.status shouldBe CheckStatus.OK
            it.source shouldBe "Art. 2. melléklet I. B) 3.1.13"
        }
        list.check("HIPA_BAND").let {
            it.status shouldBe CheckStatus.OK
            it.message.english shouldContain "tax HUF\u00A029,315"
            it.message.hu() shouldContain "adó 29\u00A0315\u00A0Ft"
        }
        list.check("VAT_EXEMPTION_DECISION").let {
            it.status shouldBe CheckStatus.ACTION
            it.message.english shouldContain "2026-12-31"
        }
        list.check("EAFA_CHANNEL").status shouldBe CheckStatus.OK
        list.status shouldBe CheckStatus.ACTION
    }

    @Test
    fun `a year without a rule book is blocked`() {
        val list = builder.build(owner, 2028, d("2027-12-20"), YearChangeInput())

        list.check("RULE_BOOK_PRESENT").status shouldBe CheckStatus.BLOCKED
        list.check("VAT_FREQUENCY").status shouldBe CheckStatus.BLOCKED
        list.check("EAFA_CHANNEL").message.hu() shouldContain "A 2028. évben az áfabevallás az eÁFA-rendszerben kötelező"
        list.status shouldBe CheckStatus.BLOCKED
    }

    @Test
    fun `a quarterly profile whose second preceding year reached 1M must switch to monthly`() {
        val old = profile(start = d("2024-01-01")).copy(vatFrequency = always(d("2024-01-01"), VatFilingFrequency.QUARTERLY))
        val figures = listOf(VatYearFigures(2025, huf(1_200_000), huf(9_000_000), 365))

        val check = builder.build(old, 2027, d("2027-01-05"), YearChangeInput(vatFigures = figures)).check("VAT_FREQUENCY")

        check.status shouldBe CheckStatus.ACTION
        check.message.english shouldContain "the rule requires monthly"
        check.message.hu() shouldContain "a szabály szerint havi kell"
        check.source shouldBe "Art. 2. melléklet I. B) 3.1.2"
    }

    @Test
    fun `without the second preceding year's VAT figures the frequency is blocked, not guessed`() {
        val old = profile(start = d("2024-01-01"))

        builder.build(old, 2027, d("2027-01-05"), YearChangeInput()).check("VAT_FREQUENCY").status shouldBe CheckStatus.BLOCKED
    }

    @Test
    fun `HIPA revenue over the banded limit blocks, missing revenue asks for it`() {
        builder
            .build(
                owner,
                2027,
                d("2027-01-05"),
                YearChangeInput(previousYearRevenue = huf(15_000_000)),
            ).check("HIPA_BAND")
            .status shouldBe
            CheckStatus.BLOCKED
        builder.build(owner, 2027, d("2027-01-05"), YearChangeInput()).check("HIPA_BAND").status shouldBe CheckStatus.ACTION
    }

    @Test
    fun `an AAM profile above the limit or inside the lock-out is blocked`() {
        val exempt = owner.copy(vatStatus = always(d("2026-06-01"), VatStatus.SMALL_BUSINESS_EXEMPT))

        builder
            .build(exempt, 2027, d("2027-01-05"), YearChangeInput(previousYearDomesticSupplies = huf(23_000_000)))
            .check("VAT_EXEMPTION_DECISION")
            .status shouldBe CheckStatus.BLOCKED
        builder
            .build(
                exempt,
                2027,
                d("2027-01-05"),
                YearChangeInput(previousYearDomesticSupplies = huf(1_000_000), lastForcedAamExitYear = 2026),
            ).check("VAT_EXEMPTION_DECISION")
            .message
            .hu() shouldContain "2028 végéig"
        builder
            .build(exempt, 2027, d("2027-01-05"), YearChangeInput(previousYearDomesticSupplies = huf(1_000_000)))
            .check("VAT_EXEMPTION_DECISION")
            .status shouldBe CheckStatus.OK
    }

    @Test
    fun `a profile gap on January 1 blocks the year`() {
        val gap = owner.copy(insurance = listOf(Period(DateRange(d("2026-06-01"), d("2026-12-31")), owner.insurance.single().value)))

        builder.build(gap, 2027, d("2027-01-05"), YearChangeInput()).check("PROFILE_COVERS_YEAR").let {
            it.status shouldBe CheckStatus.BLOCKED
            it.message.hu() shouldContain "biztosítási státusz"
        }
    }
}

class VatFrequencyRulesTest {
    private val rules2027 = RuleBook.DEFAULT.forYear(2027)

    private fun figures(
        netVat: Long,
        sales: Long = 5_000_000,
        days: Int = 365,
    ) = VatYearFigures(2025, huf(netVat), huf(sales), days)

    @Test
    fun `a new taxpayer without predecessor files monthly in its registration year and the next`() {
        VatFrequencyRules
            .forYear(
                2027,
                rules2027,
                registrationYear = 2026,
                secondPreceding = null,
                hasEuVatNumber = false,
            ).frequency shouldBe
            VatFilingFrequency.MONTHLY
    }

    @Test
    fun `monthly from 1M positive elszámolandó adó, annualised for a short year`() {
        VatFrequencyRules.forYear(2027, rules2027, 2020, figures(1_000_000), false).frequency shouldBe VatFilingFrequency.MONTHLY
        // 600 000 over 183 days is 1 196 721 a year.
        VatFrequencyRules.forYear(2027, rules2027, 2020, figures(600_000, days = 183), false).frequency shouldBe VatFilingFrequency.MONTHLY
        VatFrequencyRules.forYear(2027, rules2027, 2020, figures(999_999), false).frequency shouldBe VatFilingFrequency.QUARTERLY
    }

    @Test
    fun `annual below 250k regardless of sign with sales up to 50M and no EU number`() {
        VatFrequencyRules.forYear(2027, rules2027, 2020, figures(-249_999), false).frequency shouldBe VatFilingFrequency.ANNUAL
        VatFrequencyRules.forYear(2027, rules2027, 2020, figures(100_000, sales = 50_000_001), false).frequency shouldBe
            VatFilingFrequency.QUARTERLY
        VatFrequencyRules.forYear(2027, rules2027, 2020, figures(100_000), true).frequency shouldBe VatFilingFrequency.QUARTERLY
        VatFrequencyRules.forYear(2027, rules2027, 2020, figures(250_000), false).frequency shouldBe VatFilingFrequency.QUARTERLY
    }

    @Test
    fun `in-year switches - annual to quarterly on an EU number, annual or quarterly to monthly at 1M`() {
        VatFrequencyRules
            .inYearSwitch(
                VatFilingFrequency.ANNUAL,
                rules2027,
                huf(10_000),
                huf(100_000),
                hasEuVatNumber = true,
            )!!
            .frequency shouldBe
            VatFilingFrequency.QUARTERLY
        VatFrequencyRules.inYearSwitch(VatFilingFrequency.ANNUAL, rules2027, huf(1_000_000), huf(100_000), false)!!.citation shouldBe
            "Art. 2. melléklet I. B) 3.1.6"
        VatFrequencyRules.inYearSwitch(VatFilingFrequency.QUARTERLY, rules2027, huf(999_999), huf(100_000), false) shouldBe null
        VatFrequencyRules.inYearSwitch(VatFilingFrequency.MONTHLY, rules2027, huf(5_000_000), huf(100_000), false) shouldBe null
    }
}
