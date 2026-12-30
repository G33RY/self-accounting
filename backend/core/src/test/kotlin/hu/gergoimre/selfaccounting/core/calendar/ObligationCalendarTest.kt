package hu.gergoimre.selfaccounting.core.calendar

import hu.gergoimre.selfaccounting.core.Fixtures.always
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.profile.InsuranceStatus
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.profile.VatFilingFrequency
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ObligationCalendarTest {
    private val calendar = ObligationCalendar(RuleBook.DEFAULT)

    /** The owner's case: started 2026-06-01, monthly VAT filer with an EU VAT number, Budapest. */
    private val owner = profile(start = d("2026-06-01"))

    private fun ObligationCalendarResult.single(
        kind: ObligationKind,
        periodStart: String,
    ): Obligation = obligations.single { it.kind == kind && it.period.start == d(periodStart) }

    private fun ObligationCalendarResult.ofKind(kind: ObligationKind) = obligations.filter { it.kind == kind }

    @Test
    fun `January 2027 - the Q4 2026 2658 with its three payments is due on the 12th`() {
        val result = calendar.between(owner, d("2027-01-01"), d("2027-01-31"))

        val q4 = result.single(ObligationKind.CONTRIBUTIONS_RETURN, "2026-10-01")
        q4.period shouldBe DateRange(d("2026-10-01"), d("2026-12-31"))
        q4.deadline shouldBe d("2027-01-12")
        q4.formCode shouldBe "2658"
        q4.requirement shouldBe Requirement.UNCONDITIONAL
        q4.payments.map { it.taxType } shouldContainExactly
            listOf(TaxType.PERSONAL_INCOME_TAX, TaxType.SOCIAL_SECURITY_CONTRIBUTION, TaxType.SOCIAL_CONTRIBUTION_TAX)
        q4.payments.map { it.account } shouldContainExactly listOf("10032000-06056353", "10032000-06055802", "10032000-06055912")
        result.isBlocked shouldBe false
    }

    @Test
    fun `January 2027 - the December 2026 VAT return is due on the 20th and the A60 only with EU trade`() {
        val result = calendar.between(owner, d("2027-01-01"), d("2027-01-31"))

        val vat = result.single(ObligationKind.VAT_RETURN, "2026-12-01")
        vat.deadline shouldBe d("2027-01-20")
        vat.formCode shouldBe "2665"
        vat.requirement.isConditional shouldBe false
        vat.payments.single().account shouldBe "10032000-01076868"

        val a60 = result.single(ObligationKind.EU_RECAPITULATIVE_STATEMENT, "2026-12-01")
        a60.deadline shouldBe d("2027-01-20")
        a60.formCode shouldBe "26A60"
        a60.requirement.condition shouldBe ObligationCondition.EU_TRADE_IN_PERIOD
    }

    @Test
    fun `the A60's condition names goods acquired from another member state as well as services`() {
        // A60 sheet 02 lists intra-Community acquisitions of goods; the condition must not say services only.
        val condition = ObligationCondition.EU_TRADE_IN_PERIOD.description

        condition.english shouldContain "goods acquired from another member state"
        condition.hu() shouldContain "Közösségen belüli termékbeszerzés"
    }

    @Test
    fun `2027 deadlines rely on the unpublished 2027 swap decree, so they are provisional`() {
        val vat = calendar.between(owner, d("2027-01-01"), d("2027-01-31")).single(ObligationKind.VAT_RETURN, "2026-12-01")

        vat.provisional shouldBe true
        vat.provisionalReasons.single().hu() shouldContain "2027. évi munkanap-naptár nem végleges"
    }

    @Test
    fun `annual SZJA for the 2026 short year is due 2027-05-20 and both HIPA items 2027-05-31`() {
        val result = calendar.between(owner, d("2027-05-01"), d("2027-05-31"))

        val szja = result.single(ObligationKind.ANNUAL_INCOME_TAX_RETURN, "2026-06-01")
        szja.period shouldBe DateRange(d("2026-06-01"), d("2026-12-31"))
        szja.deadline shouldBe d("2027-05-20")
        szja.formCode shouldBe "26SZJA"

        val hipaReturn = result.single(ObligationKind.LOCAL_BUSINESS_TAX_RETURN, "2026-06-01")
        hipaReturn.deadline shouldBe d("2027-05-31")
        hipaReturn.formCode shouldBe "26HIPAK"
        // First year: the return carries the banded-method choice, so it is filed whatever the tax.
        hipaReturn.requirement shouldBe Requirement.UNCONDITIONAL
        hipaReturn.payments.single().account shouldBe null
        hipaReturn.payments
            .single()
            .note
            .hu() shouldContain "Budapest"

        val advance = result.single(ObligationKind.LOCAL_BUSINESS_TAX_ADVANCE, "2027-01-01")
        advance.deadline shouldBe d("2027-05-31")
        advance.legalBasis shouldContain "39/A. § (9)"
    }

    @Test
    fun `second year - the HIPA return is needed only if the tax exceeds the advance, and SZJA moves off a Saturday`() {
        val result = calendar.between(owner, d("2028-05-01"), d("2028-05-31"))

        result.single(ObligationKind.LOCAL_BUSINESS_TAX_RETURN, "2027-01-01").requirement.condition shouldBe
            ObligationCondition.HIPA_TAX_EXCEEDS_ADVANCE_OR_REFUND
        // 2028-05-20 is a Saturday.
        result.single(ObligationKind.ANNUAL_INCOME_TAX_RETURN, "2027-01-01").deadline shouldBe d("2028-05-22")
    }

    @Test
    fun `holiday and weekend shifts in 2027 - March 20 Saturday and August 20 national holiday`() {
        val result = calendar.between(owner, d("2027-01-01"), d("2027-12-31"))

        val february = result.single(ObligationKind.VAT_RETURN, "2027-02-01")
        february.nominalDueDate shouldBe d("2027-03-20")
        february.deadline shouldBe d("2027-03-22")
        result.single(ObligationKind.VAT_RETURN, "2027-07-01").deadline shouldBe d("2027-08-23")
        result.ofKind(ObligationKind.VAT_RETURN).map { it.deadline.toString() } shouldContainExactly
            listOf(
                "2027-01-20",
                "2027-02-22",
                "2027-03-22",
                "2027-04-20",
                "2027-05-20",
                "2027-06-21",
                "2027-07-20",
                "2027-08-23",
                "2027-09-20",
                "2027-10-20",
                "2027-11-22",
                "2027-12-20",
            )
    }

    @Test
    fun `Easter Monday after a weekend moves the Q1 2030 VAT deadline to Tuesday, flagged as estimated without a 2030 rule book`() {
        val quarterly = owner.copy(vatFrequency = always(d("2026-06-01"), VatFilingFrequency.QUARTERLY))

        val result = calendar.between(quarterly, d("2030-04-01"), d("2030-04-30"))

        val q1 = result.single(ObligationKind.VAT_RETURN, "2030-01-01")
        q1.nominalDueDate shouldBe d("2030-04-20")
        q1.deadline shouldBe d("2030-04-23")
        q1.formCode shouldBe null
        q1.provisionalReasons.first().hu() shouldContain "Nincs 2030. évi szabálykönyv"
        result.issues.single { it.code == "RULES_MISSING" }.blocking shouldBe false
    }

    /** A note on the calendar reads in the owner's language: the rule book's own research notes are Hungarian. */
    @Test
    fun `every provisional note of the 2026 and 2027 calendar reads in English and in Hungarian, without the rule book's research notes`() {
        val obligations = calendar.between(owner, d("2026-06-01"), d("2027-12-31")).obligations
        val notes = obligations.flatMap { it.provisionalReasons }.distinctBy { it.english }

        notes.map { it.english } shouldContainExactlyInAnyOrder
            listOf(
                "The chamber fee data comes from a secondary source, not from the law",
                "The chamber registration day was taken to be the start of the activity",
                "The form codes for 2027 are not confirmed yet",
                "The working-day calendar of 2027 is not final: a decree may still move working days",
            )
        notes.map { it.hu() } shouldContainExactlyInAnyOrder
            listOf(
                "A kamarai hozzájárulás adata nem jogszabályból, hanem másodlagos forrásból származik",
                "A kamarai regisztráció napját a tevékenység kezdetével azonosítottuk",
                "A 2027. évi nyomtatványkódok még nincsenek megerősítve",
                "A 2027. évi munkanap-naptár nem végleges: rendelet még áthelyezhet munkanapokat",
            )
    }

    @Test
    fun `chamber fee 2026 - a June starter pays within 5 working days, and nothing from 2027`() {
        val y2026 = calendar.between(owner, d("2026-06-01"), d("2026-12-31"))
        val fee = y2026.ofKind(ObligationKind.CHAMBER_FEE).single()
        fee.deadline shouldBe d("2026-06-08")
        fee.provisional shouldBe true
        fee.payments
            .single()
            .note
            .hu() shouldContain "5\u00A0000\u00A0Ft"

        calendar.between(owner, d("2027-01-01"), d("2027-12-31")).ofKind(ObligationKind.CHAMBER_FEE).shouldBeEmpty()
    }

    @Test
    fun `switching from quarterly to monthly VAT on July 1 changes the cadence from then`() {
        val profile =
            owner.copy(
                vatFrequency =
                    listOf(
                        Period(DateRange(d("2026-06-01"), d("2027-06-30")), VatFilingFrequency.QUARTERLY),
                        Period(DateRange(d("2027-07-01"), null), VatFilingFrequency.MONTHLY),
                    ),
            )

        val result = calendar.between(profile, d("2027-01-01"), d("2027-12-31"))

        result.ofKind(ObligationKind.VAT_RETURN).map { it.period.start.toString() to it.period.end.toString() } shouldContainExactly
            listOf(
                "2026-10-01" to "2026-12-31",
                "2027-01-01" to "2027-03-31",
                "2027-04-01" to "2027-06-30",
                "2027-07-01" to "2027-07-31",
                "2027-08-01" to "2027-08-31",
                "2027-09-01" to "2027-09-30",
                "2027-10-01" to "2027-10-31",
                "2027-11-01" to "2027-11-30",
            )
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `entering alanyi adómentesség makes VAT monthly and conditional on self-assessed tax or EU trade`() {
        val profile =
            owner.copy(
                vatStatus =
                    listOf(
                        Period(DateRange(d("2026-06-01"), d("2027-03-31")), VatStatus.STANDARD),
                        Period(DateRange(d("2027-04-01"), null), VatStatus.SMALL_BUSINESS_EXEMPT),
                    ),
                vatFrequency = always(d("2026-06-01"), VatFilingFrequency.QUARTERLY),
            )

        val result = calendar.between(profile, d("2027-04-01"), d("2027-06-30"))

        result.single(ObligationKind.VAT_RETURN, "2027-01-01").requirement shouldBe Requirement.UNCONDITIONAL
        val april = result.single(ObligationKind.VAT_RETURN, "2027-04-01")
        april.period.end shouldBe d("2027-04-30")
        april.requirement.condition shouldBe ObligationCondition.SELF_ASSESSED_OR_EU_TRADE
        result.single(ObligationKind.VAT_RETURN, "2027-05-01").deadline shouldBe d("2027-06-21")
    }

    @Test
    fun `a missing profile period is a blocking issue, not a silent gap`() {
        val profile = owner.copy(vatStatus = listOf(Period(DateRange(d("2027-03-01"), null), VatStatus.STANDARD)))

        val result = calendar.between(profile, d("2027-01-01"), d("2027-12-31"))

        val issue = result.issues.single { it.code == "VAT_STATUS_MISSING" }
        issue.blocking shouldBe true
        issue.message shouldContain "2026-06-01..2027-02-28"
        result.isBlocked shouldBe true
    }

    @Test
    fun `a frequency change in the middle of a quarter is flagged for review`() {
        val profile =
            owner.copy(
                vatFrequency =
                    listOf(
                        Period(DateRange(d("2026-06-01"), d("2027-02-14")), VatFilingFrequency.QUARTERLY),
                        Period(DateRange(d("2027-02-15"), null), VatFilingFrequency.MONTHLY),
                    ),
            )

        val issue =
            calendar
                .between(
                    profile,
                    d("2027-01-01"),
                    d("2027-12-31"),
                ).issues
                .single { it.code == "VAT_FREQUENCY_CHANGE_MID_PERIOD" }

        issue.blocking shouldBe false
        issue.message shouldContain "2027-02-15"
    }

    @Test
    fun `an annual VAT filer cannot hold an EU VAT number - blocking`() {
        val profile = owner.copy(vatFrequency = always(d("2026-06-01"), VatFilingFrequency.ANNUAL))

        val result = calendar.between(profile, d("2027-01-01"), d("2027-12-31"))

        val issues = result.issues.filter { it.code == "VAT_ANNUAL_WITH_EU_NUMBER" }
        issues.map { it.message.substringAfter("I. B) 3.1.3–3.1.4): ") }.shouldContainExactly(
            "correct the frequency for 2026-06-01..2026-12-31",
            "correct the frequency for 2027-01-01..2027-12-31",
        )
        issues.first().hu() shouldContain "javítsd a gyakoriságot erre: 2026-06-01..2026-12-31"
        issues.all { it.blocking } shouldBe true
        result.single(ObligationKind.VAT_RETURN, "2026-06-01").deadline shouldBe d("2027-02-25")
    }

    @Test
    fun `a fully suspended quarter still lists the 2658 but says the rule is unverified`() {
        val profile =
            owner.copy(
                insurance =
                    listOf(
                        Period(DateRange(d("2026-06-01"), d("2026-12-31")), InsuranceStatus.SECONDARY_JOB),
                        Period(DateRange(d("2027-01-01"), d("2027-03-31")), InsuranceStatus.SUSPENDED),
                        Period(DateRange(d("2027-04-01"), null), InsuranceStatus.SECONDARY_JOB),
                    ),
            )

        val q1 = calendar.between(profile, d("2027-04-01"), d("2027-04-30")).single(ObligationKind.CONTRIBUTIONS_RETURN, "2027-01-01")

        q1.provisionalReasons.last().hu() shouldContain "szünetel"
    }

    @Test
    fun `owner tasks - statement upload on the 3rd unshifted, BinX check after the quarter, January checklist`() {
        val result = calendar.between(owner, d("2027-01-01"), d("2027-01-31"))

        val statement = result.single(ObligationKind.BANK_STATEMENT_UPLOAD, "2026-12-01")
        statement.deadline shouldBe d("2027-01-03")
        statement.ownerTask shouldBe true
        result.single(ObligationKind.QUIET_ACCOUNT_CHECK, "2026-10-01").deadline shouldBe d("2027-01-03")
        result.single(ObligationKind.YEAR_CHANGE_CHECKLIST, "2027-01-01").deadline shouldBe d("2027-01-31")
    }

    @Test
    fun `the AAM decision for the next year is due on the last day of the year`() {
        val decision = calendar.between(owner, d("2026-12-01"), d("2026-12-31")).ofKind(ObligationKind.VAT_EXEMPTION_DECISION).single()

        decision.deadline shouldBe d("2026-12-31")
        decision.period.start shouldBe d("2027-01-01")
        decision.requirement.condition shouldBe ObligationCondition.VAT_EXEMPTION_CHANGE_WANTED
    }

    @Test
    fun `obligations come sorted by deadline and nothing falls before the business started`() {
        val result = calendar.between(owner, d("2026-01-01"), d("2026-12-31"))

        result.obligations.map { it.deadline } shouldBe result.obligations.map { it.deadline }.sorted()
        result.obligations.all { !it.period.start.isBefore(LocalDate.of(2026, 6, 1)) } shouldBe true
        result.single(ObligationKind.VAT_RETURN, "2026-06-01").deadline shouldBe d("2026-07-20")
    }
}
