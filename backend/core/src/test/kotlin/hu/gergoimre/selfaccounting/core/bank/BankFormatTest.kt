package hu.gergoimre.selfaccounting.core.bank

import hu.gergoimre.platform.core.money.CurrencyCode
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BankFormatTest {
    @Test
    fun `each bank is found by the name the accounts are configured with, and an unknown bank by none`() {
        BankFormat.of("Revolut") shouldBe BankFormat.REVOLUT
        BankFormat.of("BinX") shouldBe BankFormat.BINX
        BankFormat.of("OTP") shouldBe null
    }

    @Test
    fun `a card payment and a fee are known by each bank's own type`() {
        BankFormat.REVOLUT.isCard("Card Payment") shouldBe true
        BankFormat.REVOLUT.isCard("CARD_REFUND") shouldBe true
        BankFormat.REVOLUT.isFee("FEE") shouldBe true
        BankFormat.REVOLUT.isFee("CHRG") shouldBe false
        BankFormat.BINX.isCard("CAPA") shouldBe true
        BankFormat.BINX.isCard("DMCT") shouldBe false
        BankFormat.BINX.isFee("CHRG") shouldBe true
        BankFormat.BINX.isFee("FEE") shouldBe false
    }

    @Test
    fun `each bank reads its own export`() {
        val revolut = "Type,Product,Started Date,Completed Date,Description,Amount,Fee,Currency,State,Balance\n"

        BankFormat.REVOLUT.parse(revolut, CurrencyCode.of("HUF")).isBlocked shouldBe false
        BankFormat.BINX
            .parse(revolut, CurrencyCode.of("HUF"))
            .issues
            .single()
            .code shouldBe "UNKNOWN_LAYOUT"
    }
}
