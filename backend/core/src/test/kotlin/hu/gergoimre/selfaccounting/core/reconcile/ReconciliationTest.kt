package hu.gergoimre.selfaccounting.core.reconcile

import hu.gergoimre.selfaccounting.core.Books.OWN
import hu.gergoimre.selfaccounting.core.Books.domesticSale
import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Books.tx
import hu.gergoimre.selfaccounting.core.Catalogs
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import hu.gergoimre.selfaccounting.core.classify.InvoiceClassifier
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.matching.NavPaymentMatcher
import hu.gergoimre.selfaccounting.core.matching.OwnerExplanation
import hu.gergoimre.selfaccounting.core.matching.PayableObligation
import hu.gergoimre.selfaccounting.core.matching.PaymentMatcher
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatReturnRow
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.YearMonth

class ReconciliationTest {
    private val matcher = PaymentMatcher(SupplierMemory.EMPTY)
    private val payment = tx("Payment from EXAMPLE CLIENT KFT.", "152400.00", date = "2026-11-03")

    private fun classified(
        transaction: BankTransaction,
        category: BankCategory,
        taxType: TaxType? = null,
    ) = BankClassification(transaction, category, taxType, Text("test", english = "test"), false, emptyList())

    @Test
    fun `an outbound invoice passes when paid or not yet due, and fails when overdue`() {
        val paid = domesticSale("EV-2026-001")
        val notDue = domesticSale("EV-2026-002", due = "2026-12-31")
        val overdue = domesticSale("EV-2026-003", partner = "Late Payer Kft.", due = "2026-11-15")
        val credits =
            matcher.matchCredits(
                listOf(payment.copy(description = "Payment from EXAMPLE CLIENT KFT. EV-2026-001")),
                listOf(paid, notDue, overdue),
            )

        val check = Reconciliation.outboundInvoicesPaidOrOpen(listOf(paid, notDue, overdue), credits, asOf = d("2026-11-30"))

        check.passed shouldBe false
        check.details.size shouldBe 2
        check.details[1].english shouldContain "overdue since 2026-11-15"
        check.details[1].hu() shouldContain "lejárt 2026-11-15 óta"
        Catalogs.hu.render("check.${check.id}.title", emptyMap(), check.title) shouldBe
            "Minden kimenő számla kifizetve vagy nyitott követelés"
    }

    @Test
    fun `an unknown or revenue credit without an invoice or explanation fails the check`() {
        val stray = tx("Payment from SOMEONE KFT.", "50000.00", date = "2026-11-12")
        val credits = matcher.matchCredits(listOf(payment, stray), listOf(domesticSale()))
        val rows = listOf(classified(payment, BankCategory.REVENUE), classified(stray, BankCategory.UNKNOWN))

        Reconciliation
            .creditsHaveInvoices(rows, credits, emptyList())
            .details
            .single()
            .english shouldContain "SOMEONE"
        Reconciliation.creditsHaveInvoices(rows, credits, listOf(OwnerExplanation(stray.dedupeKey, huf(39_370), "advance"))).passed shouldBe
            true
    }

    private val november = DateRange(d("2026-11-01"), d("2026-11-30"))
    private val navLines = listOf(VatLine("s", d("2026-11-03"), VatTreatment.DOMESTIC_SALE, huf(120_000), bd("0.27"), huf(32_400)))

    @Test
    fun `the filed VAT rows match NAV invoice data within one thousand, and a gap is reported per row`() {
        val profile = profile(start = d("2026-06-01"))
        val filed = VatEngine(RuleBook.DEFAULT).computePeriod(profile, november, navLines).rows

        Reconciliation.vatReturnMatchesNavInvoices(VatEngine(RuleBook.DEFAULT), profile, november, filed, navLines).passed shouldBe true

        val wrong = filed + ("07" to VatReturnRow("07", huf(120_000), huf(38_000)))
        val check = Reconciliation.vatReturnMatchesNavInvoices(VatEngine(RuleBook.DEFAULT), profile, november, wrong, navLines)
        check.passed shouldBe false
        check.details.single().english shouldContain "Row 07"
    }

    @Test
    fun `rows 18 and 92 equal the A60 totals`() {
        val result =
            VatEngine(RuleBook.DEFAULT).computePeriod(
                profile(start = d("2026-06-01")),
                november,
                listOf(
                    VatLine(
                        "eu",
                        d("2026-11-10"),
                        VatTreatment.EU_B2B_SERVICE_SALE,
                        huf(390_120),
                        bd("0"),
                        counterpartyEuVatNumber = "DE123456789",
                    ),
                ),
            )

        Reconciliation.a60MatchesRows(result).passed shouldBe true
        Reconciliation.a60MatchesRows(result.copy(rows = result.rows + ("92" to VatReturnRow("92", huf(300_000), huf(0))))).passed shouldBe
            false
    }

    @Test
    fun `a payable due but not paid and a tax payment for no filing both fail the NAV payment check`() {
        val stray = tx("To NAV Személyi jövedelemadó beszedési számla", "-5000.00", date = "2026-11-18")
        val october = PayableObligation("vat-10", TaxType.VAT, huf(36_000), d("2026-11-20"), Text("", emptyMap(), "ÁFA 2026-10"))
        val result = NavPaymentMatcher.match(listOf(classified(stray, BankCategory.TAX_PAYMENT, TaxType.SZJA)), listOf(october))

        val check = Reconciliation.navPaymentsMatchPayables(result, d("2026-11-30"))

        check.passed shouldBe false
        check.details[0].english shouldContain "ÁFA 2026-10: HUF\u00A036,000 due 2026-11-20 not found"
        check.details[1].english shouldContain "Personal income tax (SZJA) payment HUF\u00A05,000"
    }

    @Test
    fun `quarterly átalány revenue equals the recognised credits`() {
        val profile = profile()
        val items =
            listOf(
                RevenueItem(d("2026-02-10"), huf(4_000_000), bd("0.45"), "a"),
                RevenueItem(d("2026-05-10"), huf(1_000_000), bd("0.45"), "b"),
            )
        val year = AtalanyEngine(RuleBook.DEFAULT).computeYear(profile, 2026, items)

        Reconciliation.atalanyRevenueMatchesCredits(year, items).passed shouldBe true
        Reconciliation
            .atalanyRevenueMatchesCredits(year, items.take(1))
            .details
            .first()
            .english shouldContain "2026-04-01..2026-06-30"
    }

    private fun statement(
        from: String,
        to: String,
        vararg rows: BankTransaction,
    ) = StatementPeriod("Revolut Pro", "HUF", d(from), d(to), rows.toList())

    @Test
    fun `chained statements pass, a missing month and a balance jump fail`() {
        val october = statement("2026-10-01", "2026-10-31", tx("Pro Cashback", "100.00", date = "2026-10-05", balance = "1000.00"))
        val november = statement("2026-11-01", "2026-11-30", tx("To Example Bt", "-500.00", date = "2026-11-07", balance = "500.00"))
        val jumped = statement("2026-11-01", "2026-11-30", tx("To Example Bt", "-500.00", date = "2026-11-07", balance = "400.00"))

        Reconciliation.statementContinuity(listOf(october, november), YearMonth.of(2026, 10), YearMonth.of(2026, 11)).passed shouldBe true
        Reconciliation
            .statementContinuity(
                listOf(october),
                YearMonth.of(2026, 10),
                YearMonth.of(2026, 11),
            ).details
            .single()
            .english shouldContain
            "2026-11-01..2026-11-30"
        Reconciliation
            .statementContinuity(
                listOf(october, jumped),
                YearMonth.of(2026, 10),
                YearMonth.of(2026, 11),
            ).details
            .single()
            .hu() shouldContain
            "tételek hiányoznak"
    }

    @Test
    fun `foreign VAT on a supplier invoice and a deducted AAM invoice both fail their checks`() {
        val classifier = InvoiceClassifier(OWN, RuleBook.DEFAULT)
        val irish =
            classifier.classify(
                invoice(
                    "AI-1",
                    InvoiceDirection.INBOUND,
                    "Example AI Ireland Ltd",
                    "IE",
                    listOf(item("20.00", "4.60")),
                    currency = "USD",
                ).copy(
                    foreignVatCharged = true,
                ),
                SupplierMemory.EMPTY,
            )
        val aam =
            classifier.classify(
                invoice("BT-1", InvoiceDirection.INBOUND, "Example Bt.", "HU", listOf(item("15000", exemption = "AAM"))),
                SupplierMemory.EMPTY,
            )
        val wronglyDeducted = aam.copy(items = aam.items.map { it.copy(treatment = VatTreatment.DOMESTIC_PURCHASE) })

        Reconciliation
            .noForeignVatCharged(listOf(irish, aam))
            .details
            .single()
            .english shouldContain "AI-1"
        Reconciliation.exemptSuppliersNotDeducted(listOf(aam)).passed shouldBe true
        Reconciliation.exemptSuppliersNotDeducted(listOf(wronglyDeducted)).passed shouldBe false
    }

    @Test
    fun `no statements at all fail continuity`() {
        Reconciliation
            .statementContinuity(
                emptyList(),
                YearMonth.of(2026, 10),
                YearMonth.of(2026, 10),
            ).details
            .single()
            .english shouldContain
            "No bank statements"
    }
}
