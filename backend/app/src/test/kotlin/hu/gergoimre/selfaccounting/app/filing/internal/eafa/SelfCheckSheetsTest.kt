package hu.gergoimre.selfaccounting.app.filing.internal.eafa

import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.rules.BaseRateSegment
import hu.gergoimre.selfaccounting.core.rules.BaseRates
import hu.gergoimre.selfaccounting.core.rules.DailyRateRule
import hu.gergoimre.selfaccounting.core.rules.DayCountRule
import hu.gergoimre.selfaccounting.core.rules.SelfCheckSurchargeRule
import hu.gergoimre.selfaccounting.core.rules.Sourced
import hu.gergoimre.selfaccounting.core.rules.SurchargeLimits
import hu.gergoimre.selfaccounting.nav.eafa.declaration.SelfCheckSheet
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** The 04 sheet of an M2M self-check, or why it must be filed by hand (docs/eafa-m2m.md, the owner's decisions Q4). */
class SelfCheckSheetsTest {
    private val due = LocalDate.of(2027, 4, 20)
    private val today = LocalDate.of(2027, 5, 10)

    private fun change(
        oldPayable: Long,
        newPayable: Long,
        oldCarry: Long = 0,
        newCarry: Long = 0,
        repeated: Boolean = false,
    ) = SelfCheckSheets.Change(oldPayable, newPayable, oldCarry, newCarry, repeated, due, today, LocalDate.of(2027, 4, 15))

    @Test
    fun `a self-check that changes neither payable nor carried-forward tax goes with a zero sheet`() {
        SelfCheckSheets.sheet(change(78, 78), rule = null) shouldBe
            SelfCheckSheets.Outcome.Sheet(
                SelfCheckSheet(
                    repeated = false,
                    allowanceBase = null,
                    allowanceAmount = null,
                    liabilityGrowth = 0,
                    liabilityReduction = null,
                ),
            )
        SelfCheckSheets
            .sheet(change(78, 78, repeated = true), rule = null)
            .shouldBeInstanceOf<SelfCheckSheets.Outcome.Sheet>()
            .sheet.repeated shouldBe true
    }

    @Test
    fun `more payable tax needs the surcharge rule, and while it is unset the self-check is blocked naming Art 211-212`() {
        val outcome = SelfCheckSheets.sheet(change(78, 90), rule = null).shouldBeInstanceOf<SelfCheckSheets.Outcome.Blocked>()

        outcome.issue.code shouldBe "RULES_MISSING"
        outcome.issue.key shouldBe "RULES_MISSING.selfCheckSurcharge"
        outcome.issue.blocking shouldBe true
        outcome.issue.params["law"] shouldBe SelfCheckSurchargeRule.LAW
    }

    @Test
    fun `less payable tax or a changed carry-forward is filed by hand`() {
        SelfCheckSheets
            .sheet(change(78, 60), rule = null)
            .shouldBeInstanceOf<SelfCheckSheets.Outcome.Blocked>()
            .issue.code shouldBe
            "EAFA_SELF_CHECK_MANUAL"
        SelfCheckSheets.sheet(change(0, 0, oldCarry = 20, newCarry = 10), rule = null).shouldBeInstanceOf<SelfCheckSheets.Outcome.Blocked>()
    }

    @Test
    fun `with a rule set, the surcharge goes on the sheet in thousand forints`() {
        // INVENTED rule values (no law): 3.65% a year, so 0.01% a day, rounded to whole forints.
        val rule =
            SelfCheckSurchargeRule(
                Sourced.provisional(
                    BaseRates(listOf(BaseRateSegment(LocalDate.of(2027, 1, 1), BigDecimal("0.0365"))), LocalDate.of(2027, 12, 31)),
                    "test",
                ),
                Sourced.provisional(DailyRateRule(BigDecimal.ONE, BigDecimal.ZERO, 365, 3), "test"),
                Sourced.provisional(DayCountRule(startsDayAfterDue = true, includesSelfCheckDay = true), "test"),
                Sourced.provisional(BigDecimal("1.5"), "test"),
                Sourced.provisional(SurchargeLimits(Forint.of(1), RoundingMode.HALF_UP, null), "test"),
                Sourced.provisional(emptySet(), "test"),
            )

        // 12 thousand more tax for 21 April - 10 May (20 days): 12,000,000 × 0.01% × 20 = 24,000 Ft → 24 thousand.
        val sheet = SelfCheckSheets.sheet(change(78, 12_078), rule).shouldBeInstanceOf<SelfCheckSheets.Outcome.Sheet>().sheet

        sheet shouldBe
            SelfCheckSheet(repeated = false, allowanceBase = 12_000, allowanceAmount = 24, liabilityGrowth = 12_000, liabilityReduction = 0)
    }
}
