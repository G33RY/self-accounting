package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.fx.FxRules
import hu.gergoimre.selfaccounting.core.fx.RateDate
import hu.gergoimre.selfaccounting.core.fx.VatRateDateBasis
import hu.gergoimre.selfaccounting.core.hu
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test

/**
 * The supply date (teljesítés) of a foreign supplier's invoice, where the owner owes the VAT
 * (Áfa tv. 140. § a)) and 60. § does not apply (60. § (5)), and the day of the rate its VAT base is
 * converted with (80. § (1)). The worked dates follow NAV's guide "Időszakos elszámolású ügyletekre
 * vonatkozó szabályozás változása" (sections IV and VI). Every invoice here is invented.
 */
class SupplyDatesTest {
    private val usage =
        SupplyTerms(
            number = "INV-0042",
            direction = InvoiceDirection.INBOUND,
            partnerCountry = "IE",
            issueDate = d("2026-04-02"),
            printedSupplyDate = null,
            paymentDueDate = d("2026-04-16"),
            billingKind = BillingKind.PERIODIC,
            billingPeriod = BillingPeriod(d("2026-03-01"), d("2026-03-31")),
            paidDate = null,
            ownerDate = null,
        )

    private val facts = invoice("INV-0042", InvoiceDirection.INBOUND, "Example Cloud Ltd", "IE", listOf(item("100.00")), currency = "EUR")

    private fun determined(terms: SupplyTerms): SupplyDate.Determined =
        SupplyDates.determine(terms).shouldBeInstanceOf<SupplyDate.Determined>()

    private fun undetermined(terms: SupplyTerms): Issue {
        val issue = SupplyDates.determine(terms).shouldBeInstanceOf<SupplyDate.Undetermined>().issue
        issue.code shouldBe "SUPPLY_DATE_UNKNOWN"
        issue.blocking shouldBe true
        issue.hu()
        return issue
    }

    /** The day [supply] of the invoice issued on [issued] makes the VAT base's rate day, by core's one 80. § (1) rule. */
    private fun rateDay(
        supply: SupplyDate.Determined,
        issued: String,
    ): RateDate {
        val applied = supply.applyTo(facts.copy(issueDate = d(issued)))
        return FxRules.vatRateDate(applied, applied.items.single())
    }

    @Test
    fun `monthly usage billed in arrears is supplied on its due date and converted at the issue day's rate`() {
        val supply = determined(usage)

        supply.date shouldBe d("2026-04-16")
        supply.rule shouldBe SupplyDateRule.PERIOD_DUE_DATE
        supply.basis.hu() shouldContain "58. § (1a) b)"
        rateDay(supply, "2026-04-02").date shouldBe d("2026-04-02")
        rateDay(supply, "2026-04-02").basis shouldBe VatRateDateBasis.PERIODIC_SETTLEMENT_ISSUE_DATE
    }

    @Test
    fun `usage due more than 60 days after its period is supplied on the 60th day`() {
        // NAV's guide, IV.2: period ending 31 March, due 10 June, supplied 30 May.
        val supply = determined(usage.copy(paymentDueDate = d("2026-06-10")))

        supply.date shouldBe d("2026-05-30")
        supply.rule shouldBe SupplyDateRule.PERIOD_DUE_DATE_CAPPED
    }

    @Test
    fun `usage billed in arrears is never an advance, even when paid before it falls due`() {
        // NAV's guide, VI: under 58. § (1a) b) every due date is a supply date, so no payment is an advance.
        determined(usage.copy(paidDate = d("2026-04-03"))).rule shouldBe SupplyDateRule.PERIOD_DUE_DATE
    }

    @Test
    fun `a subscription billed in advance is supplied on its issue day`() {
        val supply =
            determined(
                usage.copy(
                    issueDate = d("2026-03-05"),
                    paymentDueDate = d("2026-03-05"),
                    paidDate = d("2026-03-05"),
                    billingPeriod = BillingPeriod(d("2026-03-05"), d("2026-04-04")),
                ),
            )

        supply.date shouldBe d("2026-03-05")
        supply.rule shouldBe SupplyDateRule.PERIOD_ISSUE_DATE
        rateDay(supply, "2026-03-05").date shouldBe d("2026-03-05")
    }

    @Test
    fun `a period whose payment falls due on its last day is supplied on that last day`() {
        // NAV's guide, IV.3: due on the period's last day, so neither exception applies.
        val supply = determined(usage.copy(issueDate = d("2026-03-10"), paymentDueDate = d("2026-03-31")))

        supply.date shouldBe d("2026-03-31")
        supply.rule shouldBe SupplyDateRule.PERIOD_END
        rateDay(supply, "2026-03-10").date shouldBe d("2026-03-10")
    }

    @Test
    fun `a period paid before it ends but invoiced after it is an advance taxed on the payment day`() {
        // NAV's guide, VI example b): due 15 February, invoiced 15 March, period February, paid when due.
        val supply =
            determined(
                usage.copy(
                    billingPeriod = BillingPeriod(d("2026-02-01"), d("2026-02-28")),
                    paymentDueDate = d("2026-02-15"),
                    issueDate = d("2026-03-15"),
                    paidDate = d("2026-02-15"),
                ),
            )

        supply.date shouldBe d("2026-02-15")
        supply.rule shouldBe SupplyDateRule.PAID_BEFORE_SUPPLY
        rateDay(supply, "2026-03-15").date shouldBe d("2026-02-15")
        rateDay(supply, "2026-03-15").basis shouldBe VatRateDateBasis.ADVANCE_PAYMENT
    }

    @Test
    fun `a printed billing period makes the invoice periodic even when its kind was not read`() {
        determined(usage.copy(billingKind = null)).rule shouldBe SupplyDateRule.PERIOD_DUE_DATE
    }

    @Test
    fun `a one-off service is supplied on the completion day printed, converted at that day's rate`() {
        val supply =
            determined(
                usage.copy(
                    billingKind = BillingKind.ONE_OFF,
                    billingPeriod = null,
                    printedSupplyDate = d("2026-03-20"),
                    issueDate = d("2026-04-01"),
                    paymentDueDate = d("2026-04-15"),
                ),
            )

        supply.date shouldBe d("2026-03-20")
        supply.rule shouldBe SupplyDateRule.ONE_OFF_PRINTED
        rateDay(supply, "2026-04-01").date shouldBe d("2026-03-20")
        rateDay(supply, "2026-04-01").basis shouldBe VatRateDateBasis.TAX_POINT
    }

    @Test
    fun `a one-off service from an EU supplier without a separate supply date is supplied on its issue day`() {
        val supply = determined(usage.copy(billingKind = BillingKind.ONE_OFF, billingPeriod = null, issueDate = d("2026-04-01")))

        supply.date shouldBe d("2026-04-01")
        supply.rule shouldBe SupplyDateRule.ONE_OFF_ISSUE_DATE
    }

    @Test
    fun `a one-off service from outside the EU without a printed supply date is flagged`() {
        undetermined(usage.copy(partnerCountry = "US", billingKind = BillingKind.ONE_OFF, billingPeriod = null)).key shouldBe
            "SUPPLY_DATE_UNKNOWN.supplyDate"
    }

    @Test
    fun `a one-off service paid before it was completed is an advance taxed on the payment day`() {
        val supply =
            determined(
                usage.copy(
                    billingKind = BillingKind.ONE_OFF,
                    billingPeriod = null,
                    printedSupplyDate = d("2026-03-20"),
                    paidDate = d("2026-03-02"),
                ),
            )

        supply.date shouldBe d("2026-03-02")
        supply.rule shouldBe SupplyDateRule.PAID_BEFORE_SUPPLY
    }

    @Test
    fun `a prepayment is taxed on the day it was paid, at that day's rate`() {
        val supply =
            determined(
                usage.copy(
                    billingKind = BillingKind.PREPAYMENT,
                    billingPeriod = null,
                    issueDate = d("2026-02-20"),
                    paidDate = d("2026-02-25"),
                ),
            )

        supply.date shouldBe d("2026-02-25")
        supply.rule shouldBe SupplyDateRule.PREPAYMENT
        rateDay(supply, "2026-02-20").date shouldBe d("2026-02-25")
        rateDay(supply, "2026-02-20").basis shouldBe VatRateDateBasis.ADVANCE_PAYMENT
    }

    @Test
    fun `a prepayment without a payment date is flagged`() {
        undetermined(usage.copy(billingKind = BillingKind.PREPAYMENT, billingPeriod = null)).key shouldBe "SUPPLY_DATE_UNKNOWN.paidDate"
    }

    @Test
    fun `a periodic invoice without its period is flagged`() {
        undetermined(usage.copy(billingPeriod = null)).key shouldBe "SUPPLY_DATE_UNKNOWN.period"
    }

    @Test
    fun `a periodic invoice without a due date is flagged, since the due date decides between three days`() {
        undetermined(usage.copy(paymentDueDate = null)).key shouldBe "SUPPLY_DATE_UNKNOWN.dueDate"
    }

    @Test
    fun `a missing due date names the supplier setting for invoices that fall due on issue`() {
        val issue = undetermined(usage.copy(paymentDueDate = null))

        issue.message shouldContain
            "If this supplier's invoices are always due on their issue date (charged when issued), say so once for the supplier"
        issue.hu() shouldContain "Ha ennek a szállítónak a számlái mindig a kiállítás napján esedékesek"
    }

    /** An invented hosting subscription that charges the card on the day it is issued, and prints no due date. */
    private val hosting =
        usage.copy(
            number = "EH-2026-0311",
            partnerCountry = "DE",
            issueDate = d("2026-03-01"),
            paymentDueDate = null,
            billingPeriod = BillingPeriod(d("2026-03-01"), d("2026-03-31")),
        )

    @Test
    fun `a subscription without a due date waits for it unless the owner says the supplier's invoices fall due on issue`() {
        undetermined(hosting).key shouldBe "SUPPLY_DATE_UNKNOWN.dueDate"

        // Due on 1 March, issued then, before the period ends on 31 March: 58. § (1a) a), the issue date.
        val supply = determined(hosting.copy(dueOnIssue = true))
        supply.date shouldBe d("2026-03-01")
        supply.rule shouldBe SupplyDateRule.PERIOD_ISSUE_DATE
        supply.dueOnIssue shouldBe true
        rateDay(supply, "2026-03-01").date shouldBe d("2026-03-01")
        rateDay(supply, "2026-03-01").basis shouldBe VatRateDateBasis.PERIODIC_SETTLEMENT_ISSUE_DATE
    }

    @Test
    fun `a period invoiced after it ends and due on issue is supplied on the issue day, the 58 § (1a) b) due date`() {
        val supply = determined(hosting.copy(issueDate = d("2026-04-02"), dueOnIssue = true))

        supply.date shouldBe d("2026-04-02")
        supply.rule shouldBe SupplyDateRule.PERIOD_DUE_DATE
        supply.dueOnIssue shouldBe true
        rateDay(supply, "2026-04-02").date shouldBe d("2026-04-02")
    }

    @Test
    fun `a due date printed on the invoice wins over the owner's due-on-issue decision`() {
        val supply = determined(hosting.copy(paymentDueDate = d("2026-04-15"), dueOnIssue = true))

        supply.date shouldBe d("2026-04-15")
        supply.rule shouldBe SupplyDateRule.PERIOD_DUE_DATE
        supply.dueOnIssue shouldBe false
    }

    @Test
    fun `the owner's own supply date wins over the due-on-issue decision`() {
        val supply = determined(hosting.copy(ownerDate = d("2026-03-31"), dueOnIssue = true))

        supply.rule shouldBe SupplyDateRule.OWNER
        supply.dueOnIssue shouldBe false
    }

    @Test
    fun `an invoice whose billing kind is not known is flagged`() {
        undetermined(usage.copy(billingKind = null, billingPeriod = null)).key shouldBe "SUPPLY_DATE_UNKNOWN.kind"
    }

    @Test
    fun `a period ending before it starts is flagged`() {
        undetermined(usage.copy(billingPeriod = BillingPeriod(d("2026-03-31"), d("2026-03-01")))).key shouldBe
            "SUPPLY_DATE_UNKNOWN.periodReversed"
    }

    @Test
    fun `a period longer than 12 months is flagged, since it is split at each 31 December`() {
        val terms = usage.copy(billingPeriod = BillingPeriod(d("2026-03-01"), d("2027-03-01")), paymentDueDate = d("2027-03-15"))

        undetermined(terms).key shouldBe "SUPPLY_DATE_UNKNOWN.periodTooLong"
        determined(terms.copy(billingPeriod = BillingPeriod(d("2026-03-01"), d("2027-02-28")))).rule shouldBe SupplyDateRule.PERIOD_DUE_DATE
    }

    @Test
    fun `the owner's own supply date wins over the rules, the rate still following the billing kind`() {
        val supply = determined(usage.copy(ownerDate = d("2026-04-10")))

        supply.date shouldBe d("2026-04-10")
        supply.rule shouldBe SupplyDateRule.OWNER
        rateDay(supply, "2026-04-02").date shouldBe d("2026-04-02")
    }

    @Test
    fun `a Hungarian issuer's invoice keeps the supply date it prints, else its issue day`() {
        val domestic = usage.copy(partnerCountry = "HU", billingKind = null, billingPeriod = null, paymentDueDate = null)

        determined(domestic.copy(printedSupplyDate = d("2026-03-31"))).let {
            it.date shouldBe d("2026-03-31")
            it.rule shouldBe SupplyDateRule.ISSUER_PRINTED
        }
        determined(domestic).let {
            it.date shouldBe d("2026-04-02")
            it.rule shouldBe SupplyDateRule.ISSUER_ISSUE_DATE
        }
        determined(domestic.copy(partnerCountry = "IE", direction = InvoiceDirection.OUTBOUND)).rule shouldBe
            SupplyDateRule.ISSUER_ISSUE_DATE
    }

    /** A customs decision whose only line is the import VAT it set (Áfa tv. 155. §); its country is not needed. */
    private val customs =
        usage.copy(
            number = "VH-2026-000123",
            partnerCountry = null,
            issueDate = d("2026-11-12"),
            paymentDueDate = null,
            billingKind = null,
            billingPeriod = null,
            customsDecision = true,
        )

    @Test
    fun `import VAT paid on the day of the customs decision is dated by the decision, without asking what it bills`() {
        val supply = determined(customs.copy(paidDate = d("2026-11-12")))

        supply.date shouldBe d("2026-11-12")
        supply.rule shouldBe SupplyDateRule.CUSTOMS_DECISION
        supply.basis.english shouldContain "§ 127 (1) c)"
    }

    @Test
    fun `import VAT paid after the customs decision is deducted from the day it was paid`() {
        // Áfa tv. 127. § (1) c): the deduction needs the decision and the proof that the tax was paid.
        determined(customs.copy(paidDate = d("2026-12-03"))).date shouldBe d("2026-12-03")
    }

    @Test
    fun `import VAT not yet paid asks for the payment day`() {
        val issue = undetermined(customs)

        issue.message shouldContain "VH-2026-000123"
        SupplyDates.determine(customs).shouldBeInstanceOf<SupplyDate.Undetermined>().gap shouldBe SupplyDateGap.IMPORT_VAT_PAID
    }
}
