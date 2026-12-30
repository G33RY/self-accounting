package hu.gergoimre.selfaccounting.core.matching

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Books.OWN
import hu.gergoimre.selfaccounting.core.Books.domesticSale
import hu.gergoimre.selfaccounting.core.Books.eur
import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Books.tx
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.Text
import hu.gergoimre.selfaccounting.core.bank.BankTransaction
import hu.gergoimre.selfaccounting.core.classify.BankCategory
import hu.gergoimre.selfaccounting.core.classify.BankClassification
import hu.gergoimre.selfaccounting.core.classify.CustomerVatStatus
import hu.gergoimre.selfaccounting.core.classify.InvoiceClassifier
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection
import hu.gergoimre.selfaccounting.core.classify.InvoiceFacts
import hu.gergoimre.selfaccounting.core.classify.SupplierMemory
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.MnbRateSeries
import hu.gergoimre.selfaccounting.core.fx.VatFxElection
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class RevenueRecognizerTest {
    private val profile = profile()
    private val fx = FxConverter(MnbRateSeries(listOf(eur("2026-11-06", "390.12"), eur("2026-11-09", "391.50"))), VatFxElection.MNB)
    private val classifier = InvoiceClassifier(OWN, RuleBook.DEFAULT)

    private val euSale =
        invoice(
            "EV-2026-020",
            InvoiceDirection.OUTBOUND,
            "Example GmbH",
            "DE",
            listOf(item("1000.00")),
            issue = "2026-11-06",
            currency = "EUR",
        ).copy(
            partnerCommunityVatNumber = "DE123456789",
            customerVatStatus = CustomerVatStatus.OTHER,
        )
    private val euPayment = tx("Payment from EXAMPLE GMBH", "1000.00", date = "2026-11-09", currency = "EUR")

    private fun revenue(transaction: BankTransaction) =
        BankClassification(transaction, BankCategory.REVENUE, null, Text("test", english = "test"), false, emptyList())

    private fun recognise(
        invoice: InvoiceFacts,
        credits: List<BankTransaction>,
        policy: OutOfScopeRevenueRate = OutOfScopeRevenueRate.VAT_CONVERSION_RATE,
    ): RevenueRecognition {
        val matches = PaymentMatcher(SupplierMemory.EMPTY).matchCredits(credits, listOf(invoice)).matches
        return RevenueRecognizer(
            fx,
            policy,
        ).recognise(profile, credits.map(::revenue), matches, listOf(classifier.classify(invoice, SupplierMemory.EMPTY)))
    }

    private fun Money.sameAs(other: Long) = this shouldBe huf(other)

    @Test
    fun `a paid domestic invoice is revenue net of VAT on the credit date with the activity's cost ratio`() {
        val result = recognise(domesticSale(), listOf(tx("Payment from EXAMPLE CLIENT KFT.", "152400.00", date = "2026-11-03")))

        val item = result.items.single()
        item.netAmountHuf.sameAs(120_000)
        item.creditDate shouldBe d("2026-11-03")
        item.costRatio shouldBe bd("0.45")
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `a partial payment counts pro rata`() {
        val result = recognise(domesticSale(), listOf(tx("Payment from EXAMPLE CLIENT KFT.", "76200.00", date = "2026-11-03")))

        result.items
            .single()
            .netAmountHuf
            .sameAs(60_000)
    }

    @Test
    fun `foreign revenue is converted at the VAT rate under that policy, with the credit-date difference shown`() {
        val result = recognise(euSale, listOf(euPayment))

        result.items
            .single()
            .netAmountHuf
            .sameAs(390_120)
        result.fxDifferences
            .single()
            .difference
            .sameAs(1_380)
        result.issues.single().code shouldBe "FX_RATE_DIFFERENCE"
        result.isBlocked shouldBe false
    }

    @Test
    fun `foreign revenue is converted at the credit-date MNB rate under that policy`() {
        recognise(euSale, listOf(euPayment), OutOfScopeRevenueRate.CREDIT_DATE_MNB_RATE)
            .items
            .single()
            .netAmountHuf
            .sameAs(391_500)
    }

    @Test
    fun `foreign revenue without a Hungarian VAT base blocks while the rate question is undecided`() {
        val result = recognise(euSale, listOf(euPayment), OutOfScopeRevenueRate.UNDECIDED)

        result.items.shouldBeEmpty()
        result.issues.map { it.code } shouldBe listOf("FX_RATE_DIFFERENCE", "REVENUE_FX_RULE_UNDECIDED")
        result.issues.forEach { it.hu() }
        result.isBlocked shouldBe true
    }

    private fun recogniseWithCash(
        invoice: InvoiceFacts,
        credits: List<BankTransaction>,
        cash: List<CashPayment>,
        policy: OutOfScopeRevenueRate = OutOfScopeRevenueRate.VAT_CONVERSION_RATE,
    ): RevenueRecognition {
        val matched = PaymentMatcher(SupplierMemory.EMPTY).matchCredits(credits, listOf(invoice), cash = cash)
        return RevenueRecognizer(fx, policy).recognise(
            profile,
            credits.map(::revenue),
            matched.matches,
            listOf(classifier.classify(invoice, SupplierMemory.EMPTY)),
            cash = matched.cash,
        )
    }

    @Test
    fun `an invoice paid only in cash is revenue net of VAT on the cash date`() {
        val sale = domesticSale()

        val result = recogniseWithCash(sale, emptyList(), listOf(CashPayment(sale.id, d("2026-11-14"), huf("152400.00"), "cash-1")))

        val item = result.items.single()
        item.netAmountHuf.sameAs(120_000)
        item.creditDate shouldBe d("2026-11-14")
        item.costRatio shouldBe bd("0.45")
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `an invoice paid partly by bank and partly in cash counts once, in full`() {
        val sale = domesticSale()
        val bank = tx("Payment from EXAMPLE CLIENT KFT.", "76200.00", date = "2026-11-03")

        val result = recogniseWithCash(sale, listOf(bank), listOf(CashPayment(sale.id, d("2026-11-14"), huf("76200.00"), "cash-1")))

        result.items.map { it.creditDate to it.netAmountHuf } shouldBe
            listOf(d("2026-11-03") to huf("60000.00"), d("2026-11-14") to huf("60000.00"))
        result.items
            .map { it.reference }
            .toSet()
            .size shouldBe 2
    }

    @Test
    fun `cash for an invoice the bank already paid in full adds no revenue`() {
        val sale = domesticSale()
        val bank = tx("Payment from EXAMPLE CLIENT KFT.", "152400.00", date = "2026-11-03")

        val result = recogniseWithCash(sale, listOf(bank), listOf(CashPayment(sale.id, d("2026-11-14"), huf("152400.00"), "cash-1")))

        result.items
            .single()
            .netAmountHuf
            .sameAs(120_000)
    }

    @Test
    fun `foreign cash is converted by the same rule as a credit, on the cash date`() {
        val result =
            recogniseWithCash(
                euSale,
                emptyList(),
                listOf(CashPayment(euSale.id, d("2026-11-09"), Money(bd("1000.00"), euSale.currency), "cash-1")),
                OutOfScopeRevenueRate.CREDIT_DATE_MNB_RATE,
            )

        result.items
            .single()
            .netAmountHuf
            .sameAs(391_500)
        result.fxDifferences
            .single()
            .difference
            .sameAs(1_380)
    }

    @Test
    fun `cash on a day with no registered activity blocks`() {
        val sale = domesticSale()

        val result = recogniseWithCash(sale, emptyList(), listOf(CashPayment(sale.id, d("2019-01-10"), huf("152400.00"), "cash-1")))

        result.items.shouldBeEmpty()
        result.issues.single().code shouldBe "ACTIVITY_MISSING"
        result.issues.single().hu() shouldContain "EV-2026-001"
    }

    @Test
    fun `revenue with no invoice blocks unless the owner explains it`() {
        val stray = tx("Payment from SOMEONE KFT.", "50000.00", date = "2026-11-12")
        val recognizer = RevenueRecognizer(fx, OutOfScopeRevenueRate.VAT_CONVERSION_RATE)

        val blocked = recognizer.recognise(profile, listOf(revenue(stray)), emptyList(), emptyList())
        blocked.issues.single().code shouldBe "REVENUE_WITHOUT_INVOICE"
        blocked.issues.single().hu() shouldContain "nem tartozik hozzá számla"
        blocked.isBlocked shouldBe true

        val explained =
            recognizer.recognise(
                profile,
                listOf(revenue(stray)),
                emptyList(),
                emptyList(),
                listOf(OwnerExplanation(stray.dedupeKey, huf(39_370), "advance, invoice EV-2026-030 follows")),
            )
        explained.items.single().netAmountHuf shouldBe huf(39_370)
        explained.isBlocked shouldBe false
    }
}
