package hu.gergoimre.selfaccounting.core.signals

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.calendar.ObligationCalendar
import hu.gergoimre.selfaccounting.core.calendar.ObligationKind
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.reserve.TaxReserves
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.yearchange.VatYearFigures
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import java.time.YearMonth

class SignalsTest {
    private val signals = Signals(RuleBook.DEFAULT)

    @Test
    fun `átalány cap usage is graded 50-80-95-100 percent against the pro-rated cap`() {
        val cap = huf(22_710_970)

        signals.atalanyCapUsage(2026, huf(9_000_000), cap).shouldBeEmpty()
        signals.atalanyCapUsage(2026, huf(12_000_000), cap).single().severity shouldBe Severity.INFO
        signals.atalanyCapUsage(2026, huf(18_200_000), cap).single().let {
            it.severity shouldBe Severity.WARNING
            it.dedupeKey shouldBe "ATALANY_CAP_USAGE:2026:80"
            it.message shouldContain "80%"
            it.hu() shouldContain "határának 80%-át elérted"
        }
        signals.atalanyCapUsage(2026, huf(21_600_000), cap).single().severity shouldBe Severity.CRITICAL
        signals.atalanyCapUsage(2026, huf(22_710_971), cap).single().let {
            it.dedupeKey shouldBe "ATALANY_CAP_USAGE:2026:100"
            it.message shouldContain "lost for the whole year"
            it.hu() shouldContain "elveszik"
        }
    }

    @Test
    fun `tax-free part used up is reported once per year`() {
        signals.taxFreePartUsedUp(2026, huf(1)).shouldBeEmpty()
        signals.taxFreePartUsedUp(2026, huf(0)).single().let {
            it.dedupeKey shouldBe "TAX_FREE_PART_USED_UP:2026"
            it.data["taxFreeIncome"] shouldBe "1936800"
        }
    }

    @Test
    fun `AAM limit - 80 percent warns, crossing names the invoice and the provisional 15-day notice deadline`() {
        val upTo18m = listOf(DomesticSupply(d("2027-03-01"), "INV-1", huf(18_000_000)))
        signals.vatExemptionLimit(2027, upTo18m).single().let {
            it.code shouldBe "VAT_EXEMPTION_LIMIT_USAGE"
            it.severity shouldBe Severity.WARNING
            it.dedupeKey shouldBe "VAT_EXEMPTION_LIMIT:2027:80"
        }

        val crossing =
            upTo18m + DomesticSupply(d("2027-09-10"), "INV-2", huf(3_000_000)) + DomesticSupply(d("2027-09-12"), "INV-3", huf(2_000_000))
        val signal = signals.vatExemptionLimit(2027, crossing).single()

        signal.code shouldBe "VAT_EXEMPTION_LIMIT_EXCEEDED"
        signal.severity shouldBe Severity.CRITICAL
        signal.data["crossingReference"] shouldBe "INV-3"
        // 2027-09-12 + 15 days = Monday 2027-09-27.
        signal.data["noticeDeadline"] shouldBe "2027-09-27"
        signal.message shouldContain "INV-3"
        signal.message shouldContain "(the 15-day deadline is not final)."
        signal.hu() shouldContain "(a 15 napos határidő nem végleges)."
        signal.params.keys shouldNotContain "noticeSource"
        signal.message shouldContain "until the end of 2029"
        signal.hu() shouldContain "2029 végéig"
    }

    @Test
    fun `AAM chosen at registration mid-year pro-rates the limit by days`() {
        val signal =
            signals
                .vatExemptionLimit(
                    2027,
                    listOf(DomesticSupply(d("2027-08-01"), "INV-1", huf(9_000_000))),
                    registeredOn = d("2027-07-01"),
                ).single()

        // 22 000 000 × 184 / 365 = 11 090 410.96, rounded down.
        signal.data["limit"] shouldBe "11090410"
        signal.data["level"] shouldBe "80"
        signal.message shouldContain "§ 189"
        signal.hu() shouldContain "időarányosított határ"
    }

    @Test
    fun `VAT frequency - a quarterly filer reaching 1M YTD must switch now, and last year's figures give next year`() {
        val owner = profile(start = d("2024-01-01"))
        val ytd = VatYearFigures(2027, netVat = huf(1_050_000), sales = huf(6_000_000), registeredDays = 181)
        val lastYear = VatYearFigures(2026, netVat = huf(200_000), sales = huf(3_000_000), registeredDays = 365)

        val result = signals.vatFrequencyOutlook(owner, d("2027-06-30"), VatFilingFrequency.QUARTERLY, ytd, lastYear)

        result.map { it.code } shouldContainExactly listOf("VAT_FREQUENCY_SWITCH_NOW", "VAT_FREQUENCY_OUTLOOK")
        result[0].severity shouldBe Severity.CRITICAL
        result[0].message shouldContain "(Tax Procedure Act, Annex 2, I. B) 3.1.5)"
        result[0].hu() shouldContain "(Art. 2. melléklet I. B) 3.1.5)"
        result.forEach { it.message shouldNotContain "melléklet" }
        result[0].hu() shouldContain "Rögzítsd az új gyakoriságot"
        result[1].hu() shouldContain "negyedéves"
        result[1].data["frequency"] shouldBe "QUARTERLY"
        result[1].data["yearAfter"] shouldBe "MONTHLY"
    }

    @Test
    fun `VAT frequency outlook without last year's figures is a warning`() {
        val ytd = VatYearFigures(2027, netVat = huf(10_000), sales = huf(100_000), registeredDays = 59)

        val outlook =
            signals
                .vatFrequencyOutlook(
                    profile(start = d("2024-01-01")),
                    d("2027-02-28"),
                    VatFilingFrequency.QUARTERLY,
                    ytd,
                    null,
                ).single()

        outlook.severity shouldBe Severity.WARNING
        outlook.data["frequency"] shouldBe "UNKNOWN"
    }

    @Test
    fun `reserve adds the unpaid returns, the VAT so far, the running quarter's SZJA, TB and szocho, and the HIPA accrued so far`() {
        val owner = profile(start = d("2026-01-01"))
        val revenue = listOf(RevenueItem(d("2027-02-15"), huf(3_000_000), bd("0.45"), "r1"))
        val quarter = AtalanyEngine(RuleBook.DEFAULT).computeYear(owner, 2027, revenue).quarters.single { it.quarter == Quarter(2027, 1) }

        val reserve =
            TaxReserves(
                RuleBook.DEFAULT,
            ).on(owner, d("2027-03-31"), revenue, unpaidReturns = huf(250_000), vatSoFar = huf(40_000), hipaAdvancePaid = huf(0))
        val signal = signals.reserve(reserve).single()

        // 3M in 90 days projects to 12 166 667 for the year: band 6M, tax 120 000, of which 90/365 accrued.
        signal.data["localBusinessTax"] shouldBe "29589"
        signal.data["personalIncomeTax"] shouldBe quarter.personalIncomeTaxAdvance.amount.toPlainString()
        signal.data["socialSecurity"] shouldBe quarter.socialSecurity.amount.toPlainString()
        val total =
            huf(250_000) + huf(40_000) + quarter.personalIncomeTaxAdvance + quarter.socialSecurity + quarter.socialContributionTax +
                huf(29_589)
        signal.data["total"] shouldBe total.amount.toPlainString()
        reserve.total shouldBe total
        signal.dedupeKey shouldBe "RESERVE_RECOMMENDATION:2027 Q1"
        signal.current shouldBe true
        signal.message shouldContain "returns not paid yet HUF\u00A0250,000, VAT so far HUF\u00A040,000"
        signal.message shouldContain "Computed with provisional rules"
        signal.hu() shouldContain "Ideiglenes szabályokkal"
        // A quarter goes into a text as its period, which every screen writes as "Q1 2027" / "2027. I. negyedév".
        signal.message shouldContain "social contribution tax (szocho) HUF"
        signal.message shouldContain "(2027-01-01..2027-03-31)"
        signal.message shouldNotContain "2027 Q1"
    }

    @Test
    fun `provisional rules are flagged for 2027, nothing for 2026, and a missing year is critical`() {
        signals.provisionalRulesInUse(2027).single().let {
            it.message shouldContain "minimum wage"
            it.message shouldNotContain "minimumWage"
            it.message shouldNotContain
                RuleBook.DEFAULT
                    .forYear(2027)
                    .minimumWage.source
            it.hu() shouldContain "A 2027. évben ideiglenes szabályokkal"
            it.hu() shouldContain "minimálbér"
        }
        signals.provisionalRulesInUse(2026).shouldBeEmpty()
        signals.provisionalRulesInUse(2030).single().severity shouldBe Severity.CRITICAL
    }

    @Test
    fun `deadline reminders step 7-3-1-0-overdue, owner tasks one level milder, done ones silent`() {
        val obligations =
            ObligationCalendar(
                RuleBook.DEFAULT,
            ).between(profile(start = d("2026-06-01")), d("2027-01-01"), d("2027-01-31")).obligations
        val contributions = obligations.single { it.kind == ObligationKind.CONTRIBUTIONS_RETURN }
        val statement = obligations.single { it.kind == ObligationKind.BANK_STATEMENT_UPLOAD }

        val onJan8 = signals.deadlines(obligations, doneKeys = emptySet(), today = d("2027-01-08"))
        onJan8.single { it.data["obligation"] == contributions.key }.let {
            it.severity shouldBe Severity.INFO
            it.dedupeKey shouldBe "DEADLINE:${contributions.key}:7"
            it.hu() shouldContain "2027-01-12 napján jár le: Járulékbevallás"
        }
        onJan8.single { it.data["obligation"] == statement.key }.let {
            it.code shouldBe "DEADLINE_OVERDUE"
            it.hu() shouldContain "Lejárt"
            it.severity shouldBe Severity.WARNING
        }
        signals.deadlines(obligations, emptySet(), d("2027-01-12")).single { it.data["obligation"] == contributions.key }.severity shouldBe
            Severity.CRITICAL
        signals
            .deadlines(
                obligations,
                setOf(contributions.key),
                d("2027-01-12"),
            ).none { it.data["obligation"] == contributions.key } shouldBe
            true
    }

    /** An alert read days after it was raised still holds: its text names the deadline day, never a count of days. */
    @Test
    fun `a deadline reminder names its deadline day, so its text never goes stale`() {
        val obligations =
            ObligationCalendar(
                RuleBook.DEFAULT,
            ).between(profile(start = d("2026-06-01")), d("2027-01-01"), d("2027-01-31")).obligations
        val contributions = obligations.single { it.kind == ObligationKind.CONTRIBUTIONS_RETURN }

        fun on(day: String) = signals.deadlines(obligations, emptySet(), d(day)).single { it.data["obligation"] == contributions.key }

        on("2027-01-11").message shouldStartWith "Due on 2027-01-12: "
        on("2027-01-09").message shouldBe on("2027-01-11").message
        on("2027-01-13").message shouldStartWith "Overdue, the deadline was 2027-01-12: "
        on("2027-01-21").message shouldBe on("2027-01-13").message
        on("2027-01-21").hu() shouldStartWith "Lejárt, a határidő 2027-01-12 volt: "
        on("2027-01-11").hu() shouldStartWith "2027-01-12 napján jár le: "
        on("2027-01-13").message shouldNotContain " day"
    }

    @Test
    fun `an overdue VAT return is spelled ÁFA-bevallás as everywhere in the app, with ordinary hyphens`() {
        val obligations =
            ObligationCalendar(
                RuleBook.DEFAULT,
            ).between(profile(start = d("2026-06-01")), d("2027-01-01"), d("2027-01-31")).obligations
        val vat = obligations.first { it.kind == ObligationKind.VAT_RETURN }

        val overdue = signals.deadlines(obligations, emptySet(), vat.deadline.plusDays(2)).single { it.data["obligation"] == vat.key }

        overdue.code shouldBe "DEADLINE_OVERDUE"
        // An ordinary hyphen: the web keeps the word whole when it shows the text (U+2011 draws as a dot in the app's font).
        overdue.hu() shouldContain " volt: ÁFA-bevallás és -befizetés"
        overdue.hu() shouldNotContain "Áfabevallás"
    }

    @Test
    fun `a monthly statement is missing once the 3rd of the next month has passed`() {
        val owner = profile(start = d("2026-06-01"))
        val uploaded = (6..10).map { YearMonth.of(2026, it) }.toSet()

        signals.missingBankStatements(owner, "Revolut", uploaded, d("2027-01-05")).map { it.data["month"] } shouldContainExactly
            listOf("2026-11", "2026-12")
        signals.missingBankStatements(owner, "Revolut", uploaded, d("2027-01-03")).map { it.data["month"] } shouldContainExactly
            listOf("2026-11")
    }

    @Test
    fun `a quarterly statement is missing once the 5th of the month after the quarter has passed`() {
        val owner = profile(start = d("2026-06-01"))
        val uploaded = setOf(Quarter(2026, 2))

        signals.missingQuarterlyStatements(owner, "BinX e-pénz", uploaded, d("2026-10-05")).shouldBeEmpty()
        val missing = signals.missingQuarterlyStatements(owner, "BinX e-pénz", uploaded, d("2027-01-06"))

        missing.map { it.data["quarter"] } shouldContainExactly listOf("2026 Q3", "2026 Q4")
        missing.first().severity shouldBe Severity.WARNING
        missing.first().dedupeKey shouldBe "BANK_STATEMENT_MISSING:BinX e-pénz:2026 Q3"
        missing.first().message shouldBe
            "The 2026-07-01..2026-09-30 export of BinX e-pénz is missing: upload it, the quarter's reconciliation is not complete " +
            "without it"
    }

    @Test
    fun `uncategorised items are a warning with their count, saying the returns wait for them, keyed by the items`() {
        signals.uncategorisedItems(0, null, "none").shouldBeEmpty()
        signals.uncategorisedItems(5, d("2027-01-02"), "abc").single().let {
            it.severity shouldBe Severity.WARNING
            it.message shouldBe "5 items wait for a category, the oldest from 2027-01-02: the returns they belong to wait for them"
            it.hu() shouldContain "5 tétel"
            it.hu() shouldContain "bevallások"
            it.dedupeKey shouldBe "UNCATEGORISED_ITEMS:5:abc"
        }
    }

    @Test
    fun `the items waiting for a category are a state whose alert is news only when no fewer wait`() {
        val five = signals.uncategorisedItems(5, d("2027-01-02"), "abc").single()

        five.current shouldBe true
        five.isNewsAgainst(mapOf("count" to "4")) shouldBe true
        five.isNewsAgainst(mapOf("count" to "5")) shouldBe true
        five.isNewsAgainst(mapOf("count" to "6")) shouldBe false
        signals.provisionalRulesInUse(2030).single().current shouldBe false
    }
}
