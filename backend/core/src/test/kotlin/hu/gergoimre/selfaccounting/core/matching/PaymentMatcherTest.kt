package hu.gergoimre.selfaccounting.core.matching

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.selfaccounting.core.Books.domesticSale
import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Books.tx
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.PartnerKeys
import hu.gergoimre.selfaccounting.core.classify.SupplierDecision
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.classify.TaxType
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.money.money
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test

class PaymentMatcherTest {
    private val matcher = PaymentMatcher(SupplierMemory.EMPTY)
    private val payment = tx("Payment from EXAMPLE CLIENT KFT.", "152400.00", date = "2026-11-03", type = "Deposit")

    @Test
    fun `a payment with the invoice's amount from its customer settles it in full`() {
        val result = matcher.matchCredits(listOf(payment), listOf(domesticSale()))

        result.matches
            .single()
            .allocations
            .single()
            .amount shouldBe huf("152400.00")
        result.openInvoices.shouldBeEmpty()
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `two open invoices with the same amount are a question, never a pick`() {
        val result = matcher.matchCredits(listOf(payment), listOf(domesticSale("EV-1"), domesticSale("EV-2")))

        result.matches.shouldBeEmpty()
        result.unmatchedTransactions shouldBe listOf(payment)
        result.issues.single().code shouldBe "PAYMENT_AMBIGUOUS"
        result.issues.single().hu() shouldContain "melyiket fizeti?"
    }

    @Test
    fun `the invoice number in the description decides between equal invoices`() {
        val withNumber = payment.copy(description = "Payment from EXAMPLE CLIENT KFT. EV-2026-002")

        val result = matcher.matchCredits(listOf(withNumber), listOf(domesticSale("EV-2026-001"), domesticSale("EV-2026-002")))

        result.matches
            .single()
            .allocations
            .single()
            .invoice.number shouldBe "EV-2026-002"
    }

    @Test
    fun `two partial payments add up to the invoice`() {
        val first = tx("Payment from EXAMPLE CLIENT KFT.", "52400.00", date = "2026-11-03")
        val second = tx("Payment from EXAMPLE CLIENT KFT.", "100000.00", date = "2026-11-20")

        val result = matcher.matchCredits(listOf(second, first), listOf(domesticSale()))

        result.matches.map { it.allocations.single().amount } shouldBe listOf(huf("52400.00"), huf("100000.00"))
        result.openInvoices.shouldBeEmpty()
    }

    @Test
    fun `one payment settling two invoices of the customer exactly is split over both`() {
        val two = listOf(domesticSale("EV-1"), domesticSale("EV-2").copy(items = listOf(item("10000", "2700", "0.27"))))

        val result = matcher.matchCredits(listOf(payment.copy(amount = huf("165100.00"))), two)

        result.matches
            .single()
            .allocations
            .map { it.invoice.number } shouldBe listOf("EV-1", "EV-2")
    }

    @Test
    fun `an overpayment is a question`() {
        val result = matcher.matchCredits(listOf(payment.copy(amount = huf("200000.00"))), listOf(domesticSale()))

        result.issues.single().code shouldBe "PAYMENT_EXCEEDS_INVOICE"
        result.issues.single().hu() shouldContain "számlából csak"
    }

    @Test
    fun `a matching amount from a differently named payer is not matched on amount alone`() {
        val result = matcher.matchCredits(listOf(payment.copy(counterparty = "OTHER NAME KFT.")), listOf(domesticSale()))

        result.matches.shouldBeEmpty()
        result.issues.single().code shouldBe "PAYMENT_NAME_MISMATCH"
    }

    @Test
    fun `a customer payment before the invoice was issued does not pay it`() {
        val result = matcher.matchCredits(listOf(payment), listOf(domesticSale(issue = "2026-11-05")))

        result.matches.shouldBeEmpty()
        result.openInvoices.single().remaining shouldBe huf("152400")
    }

    @Test
    fun `a payment in another currency than the partner's invoice is flagged for a manual match`() {
        val result =
            matcher.matchCredits(
                listOf(payment.copy(currency = CurrencyCode.EUR, amount = money("480.00", "EUR"), fee = money("0", "EUR"))),
                listOf(domesticSale()),
            )

        result.issues.single().code shouldBe "CROSS_CURRENCY_PAYMENT"
    }

    @Test
    fun `a cash payment settles the part of the invoice the bank left open`() {
        val sale = domesticSale()
        val bank = tx("Payment from EXAMPLE CLIENT KFT.", "52400.00", date = "2026-11-03")
        val cash = CashPayment(sale.id, d("2026-11-20"), huf("100000.00"), "cash-1")

        val result = matcher.matchCredits(listOf(bank), listOf(sale), cash = listOf(cash))

        result.matches.map { it.allocations.single().amount } shouldBe listOf(huf("52400.00"))
        result.cash.map { it.allocation.amount } shouldBe listOf(huf("100000.00"))
        result.openInvoices.shouldBeEmpty()
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `a bank credit after a cash payment of the whole invoice finds nothing open to pay`() {
        val sale = domesticSale()
        val cash = CashPayment(sale.id, d("2026-11-03"), huf("152400.00"), "cash-1")

        val result = matcher.matchCredits(listOf(payment.copy(bookedAt = payment.bookedAt.plusDays(5))), listOf(sale), cash = listOf(cash))

        result.matches.shouldBeEmpty()
        result.cash
            .single()
            .allocation.amount shouldBe huf("152400.00")
        result.openInvoices.shouldBeEmpty()
    }

    @Test
    fun `cash beyond what the bank left open counts only up to the invoice and blocks until the owner corrects it`() {
        val sale = domesticSale()
        val cash = CashPayment(sale.id, d("2026-11-20"), huf("152400.00"), "cash-1")

        val result = matcher.matchCredits(listOf(payment), listOf(sale), cash = listOf(cash))

        result.matches
            .single()
            .allocations
            .single()
            .amount shouldBe huf("152400.00")
        result.cash.shouldBeEmpty()
        result.openInvoices.shouldBeEmpty()
        val issue = result.issues.single()
        issue.code shouldBe "CASH_PAYMENT_EXCEEDS_INVOICE"
        issue.blocking shouldBe true
        issue.hu() shouldContain "EV-2026-001"
    }

    @Test
    fun `a credit the owner linked to the invoice counts before a later cash payment`() {
        val sale = domesticSale()
        val linked =
            PaymentMatch(
                tx("EXAMPLE CLIENT", "100000.00", date = "2026-11-03"),
                listOf(PaymentAllocation(sale, huf("100000.00"))),
                Text("t", english = "t"),
            )
        val cash = CashPayment(sale.id, d("2026-11-20"), huf("100000.00"), "cash-1")

        val result = matcher.matchCredits(emptyList(), listOf(sale), cash = listOf(cash), linked = listOf(linked))

        result.matches shouldBe listOf(linked)
        result.cash
            .single()
            .allocation.amount shouldBe huf("52400.00")
        result.issues.single().code shouldBe "CASH_PAYMENT_EXCEEDS_INVOICE"
    }

    @Test
    fun `a card charge a few days before the supplier's invoice matches it through the descriptor alias`() {
        val memory =
            SupplierMemory(
                listOf(
                    SupplierDecision(
                        PartnerKeys.name("Claude"),
                        aliasOf = "EXAMPLE AI IRELAND",
                        decidedBy = "owner",
                        decidedOn = d("2026-11-01"),
                    ),
                ),
            )
        val bill =
            invoice(
                "AI-1",
                InvoiceDirection.INBOUND,
                "Example AI Ireland Ltd",
                "IE",
                listOf(item("20.00")),
                issue = "2026-11-05",
                currency = "USD",
            )

        val result = PaymentMatcher(memory).matchDebits(listOf(tx("Claude", "-20.00", date = "2026-11-02", currency = "USD")), listOf(bill))

        result.matches
            .single()
            .allocations
            .single()
            .invoice.number shouldBe "AI-1"
    }
}

class NavPaymentMatcherTest {
    private fun vatPayment(
        amount: String,
        date: String,
    ) = BankClassification(
        tx("To NAV Általános forgalmi adó bevételi számla", "-$amount", date = date),
        BankCategory.TAX_PAYMENT,
        TaxType.VAT,
        Text("test", english = "test"),
        false,
        emptyList(),
    )

    private val october = PayableObligation("vat-2026-10", TaxType.VAT, huf(36_000), d("2026-11-20"), Text("", emptyMap(), "ÁFA 2026-10"))

    @Test
    fun `a VAT payment of the payable amount before the due date pays that return`() {
        val result = NavPaymentMatcher.match(listOf(vatPayment("36000", "2026-11-18")), listOf(october))

        result.matches.single().obligation shouldBe october
        result.unpaidObligations.shouldBeEmpty()
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `a narrower window attributes a short payment to the one return due near it`() {
        val november = PayableObligation("vat-2026-11", TaxType.VAT, huf(20_000), d("2026-12-21"), Text("", emptyMap(), "ÁFA 2026-11"))
        val payment = listOf(vatPayment("30000", "2026-11-18"))

        // Both returns are within 60 days, and neither amount fits: a question.
        NavPaymentMatcher.match(payment, listOf(october, november)).matches.shouldBeEmpty()
        val narrow = NavPaymentMatcher.match(payment, listOf(october, november), windowDays = 20)

        narrow.matches.single().obligation shouldBe october
        narrow.matches
            .single()
            .reason.params["days"] shouldBe "20"
    }

    @Test
    fun `a late or short payment is matched and reported`() {
        val result = NavPaymentMatcher.match(listOf(vatPayment("35000", "2026-11-23")), listOf(october))

        result.matches.single().difference shouldBe huf(-1_000)
        result.issues.map { it.code } shouldBe listOf("NAV_PAYMENT_AMOUNT_DIFFERS", "NAV_PAYMENT_LATE")
        result.issues[0].hu() shouldContain "összeggel kevesebbet"
        result.issues[1].hu() shouldContain "késedelmi pótlékot"
        result.matches
            .single()
            .reason
            .hu()
    }

    @Test
    fun `a payment fitting two payables is a question`() {
        val november = october.copy(id = "vat-2026-11", dueDate = d("2026-12-21"), description = Text("", emptyMap(), "ÁFA 2026-11"))

        val result = NavPaymentMatcher.match(listOf(vatPayment("36000", "2026-12-01")), listOf(october, november))

        result.matches.shouldBeEmpty()
        result.issues.single().code shouldBe "NAV_PAYMENT_AMBIGUOUS"
    }

    @Test
    fun `a tax payment for no known filing is unexplained`() {
        val result = NavPaymentMatcher.match(listOf(vatPayment("5000", "2026-11-18")), emptyList())

        result.unmatchedPayments.size shouldBe 1
        result.issues.single().code shouldBe "NAV_PAYMENT_UNEXPLAINED"
        result.issues.single().hu() shouldContain "egyik bevallás fizetendőjéhez sem illik"
    }

    @Test
    fun `a payment's texts name its tax in the reader's language, never by its code`() {
        val vat = NavPaymentMatcher.match(listOf(vatPayment("5000", "2026-11-18")), emptyList()).issues.single()
        val szja =
            NavPaymentMatcher
                .match(listOf(vatPayment("5000", "2026-11-18").copy(taxType = TaxType.SZJA)), emptyList())
                .issues
                .single()

        vat.hu() shouldStartWith "ÁFA-befizetés, "
        vat.message shouldStartWith "VAT payment HUF\u00A05,000"
        szja.message shouldStartWith "Personal income tax (SZJA) payment HUF\u00A05,000"
        szja.hu() shouldStartWith "SZJA-befizetés, "
    }
}
