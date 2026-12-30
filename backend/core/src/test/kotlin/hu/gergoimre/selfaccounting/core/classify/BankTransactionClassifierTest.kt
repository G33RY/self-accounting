package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Books.tx
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class BankTransactionClassifierTest {
    private val classifier = BankTransactionClassifier(RuleBook.DEFAULT, ownAccountNames = setOf("HUF Pro"))
    private val none = SupplierMemory.EMPTY
    private val customers = setOf("Example Client Kft.")

    private fun remember(
        key: String,
        category: BankCategory,
        aliasOf: String? = null,
    ) = SupplierDecision(key, bankCategory = category, aliasOf = aliasOf, decidedBy = "owner", decidedOn = d("2026-11-20"))

    @Test
    fun `the partner the owner chose for a row decides its category, whatever name the bank printed`() {
        val memory =
            SupplierMemory(
                listOf(
                    remember(PartnerKeys.partner("p-1"), BankCategory.BUSINESS_EXPENSE),
                    remember(PartnerKeys.name("Card Shop"), BankCategory.PRIVATE),
                ),
            )

        val result = classifier.classify(tx("CARD SHOP", "-4990.00", type = "Card Payment"), memory, partnerId = "p-1")

        result.category shouldBe BankCategory.BUSINESS_EXPENSE
    }

    @Test
    fun `a payment from a customer on our outbound invoices is revenue`() {
        val result = classifier.classify(tx("Payment from EXAMPLE CLIENT KFT.", "152400.00", type = "Deposit"), none, customers)

        result.category shouldBe BankCategory.REVENUE
        result.needsReview shouldBe false
    }

    @Test
    fun `incoming money from someone unknown blocks until the owner says what it is`() {
        val result = classifier.classify(tx("Payment from SOMEONE ELSE", "50000.00", type = "Deposit"), none, customers)

        result.category shouldBe BankCategory.UNKNOWN
        result.needsReview shouldBe true
        result.issues.single().code shouldBe "UNKNOWN_INCOMING"
        result.issues.single().blocking shouldBe true
    }

    @Test
    fun `an unknown outgoing transfer is asked about without blocking, and the answer is remembered`() {
        val transfer = tx("To Example Bt", "-15000.00")

        classifier
            .classify(transfer, none)
            .issues
            .single()
            .code shouldBe "UNKNOWN_OUTGOING"
        classifier
            .classify(transfer, none)
            .issues
            .single()
            .blocking shouldBe false

        val memory = SupplierMemory(listOf(remember(PartnerKeys.name("Example Bt"), BankCategory.PRIVATE)))
        classifier.classify(transfer, memory).category shouldBe BankCategory.PRIVATE
    }

    @Test
    fun `a card payment is recognised by its merchant descriptor through the supplier memory`() {
        val memory =
            SupplierMemory(listOf(remember(PartnerKeys.name("Claude"), BankCategory.BUSINESS_EXPENSE, aliasOf = "EXAMPLE AI IRELAND")))

        val result = classifier.classify(tx("Claude", "-7400.00", type = "Card Payment"), memory)

        result.category shouldBe BankCategory.BUSINESS_EXPENSE
        result.basis.key shouldBe "supplierDecision"
        result.basis.hu() shouldContain "a döntésed"
    }

    @Test
    fun `cashback is held for one owner decision because its treatment is not settled`() {
        val cashback = tx("Pro Cashback", "412.37", type = "CASHBACK")

        val asked = classifier.classify(cashback, none)
        asked.category shouldBe BankCategory.CASHBACK
        asked.issues.single().code shouldBe "CASHBACK_TREATMENT_UNKNOWN"
        asked.issues.single().blocking shouldBe true

        val memory = SupplierMemory(listOf(remember(PartnerKeys.name("Pro Cashback"), BankCategory.PRIVATE)))
        classifier.classify(cashback, memory).category shouldBe BankCategory.PRIVATE
    }

    @Test
    fun `a transfer to the NAV VAT account is a VAT payment`() {
        val result = classifier.classify(tx("To NAV Általános forgalmi adó bevételi számla", "-36000.00"), none)

        result.category shouldBe BankCategory.TAX_PAYMENT
        result.taxType shouldBe TaxType.VAT
        result.needsReview shouldBe false
    }

    @Test
    fun `a tax payment is recognised from the NAV account number however it is written`() {
        classifier.classify(tx("To 10032000 06056353", "-12000.00"), none).taxType shouldBe TaxType.SZJA
        classifier.classify(tx("Közlemény 10032000-06055802", "-30000.00"), none).taxType shouldBe TaxType.TB
    }

    @Test
    fun `money coming from a tax account is a refund to confirm, not revenue`() {
        val result = classifier.classify(tx("Payment from NAV Általános forgalmi adó bevételi számla", "20000.00"), none)

        result.issues.single().code shouldBe "TAX_REFUND"
        result.issues.single().blocking shouldBe true
    }

    @Test
    fun `money between the owner's own pockets is an own transfer`() {
        classifier.classify(tx("To HUF Pro", "25000.00"), none).category shouldBe BankCategory.OWN_TRANSFER
        classifier.classify(tx("Exchanged to EUR", "-40000.00", type = "Exchange"), none).category shouldBe BankCategory.OWN_TRANSFER
    }

    @Test
    fun `a remembered expense on an incoming row is a question, because it may be a refund`() {
        val memory = SupplierMemory(listOf(remember(PartnerKeys.name("Claude"), BankCategory.BUSINESS_EXPENSE)))

        val result = classifier.classify(tx("Claude", "7400.00", type = "Card Refund"), memory)

        result.issues.single().code shouldBe "DECISION_DIRECTION_MISMATCH"
        result.issues.single().blocking shouldBe true
    }
}
