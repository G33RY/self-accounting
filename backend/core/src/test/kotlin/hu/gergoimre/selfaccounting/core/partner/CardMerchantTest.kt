package hu.gergoimre.selfaccounting.core.partner

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CardMerchantTest {
    private fun names(descriptor: String) = CardMerchant.names(descriptor).map { it.normalised }

    @Test
    fun `a card merchant is tried by its whole name, then by its leading words while four characters long`() {
        names("Examplehost.com Kft") shouldBe listOf("EXAMPLEHOST COM", "EXAMPLEHOST")
        names("EXAMPLETRONIC BUDAPEST 1234") shouldBe listOf("EXAMPLETRONIC BUDAPEST 1234", "EXAMPLETRONIC BUDAPEST", "EXAMPLETRONIC")
        names("The Corner Cafe") shouldBe listOf("THE CORNER CAFE", "THE CORNER")
        names("  ").shouldBeEmpty()
    }

    @Test
    fun `behind a payment processor's prefix the merchant is tried, never the processor alone`() {
        names("BARION *EXAMPLESHOP") shouldBe listOf("BARION EXAMPLESHOP", "EXAMPLESHOP")
        names("PAYPAL *EXAMPLESTORE") shouldBe listOf("PAYPAL EXAMPLESTORE", "EXAMPLESTORE")
        names("SUMUP *Example Bakery") shouldBe listOf("SUMUP EXAMPLE BAKERY", "EXAMPLE BAKERY", "EXAMPLE")
        names("SQ *EXAMPLE CAFE") shouldBe listOf("SQ EXAMPLE CAFE", "EXAMPLE CAFE", "EXAMPLE")
        names("Google *Exampleapp") shouldBe listOf("GOOGLE EXAMPLEAPP", "EXAMPLEAPP")
        names("PayPal * Examplestore 4029357733") shouldBe
            listOf("PAYPAL EXAMPLESTORE 4029357733", "EXAMPLESTORE 4029357733", "EXAMPLESTORE")
    }

    @Test
    fun `an Amazon Marketplace charge is known by the marketplace, without the order reference that changes on every charge`() {
        names("AMZN Mktp DE*1A2B3C4D5") shouldBe listOf("AMZN MKTP")
        names("AMZN MKTP DE 7Z8Y9X0W1") shouldBe listOf("AMZN MKTP")
    }

    @Test
    fun `a processor's name without the star is a merchant of its own`() {
        names("GOOGLE CLOUD EMEA") shouldBe listOf("GOOGLE CLOUD EMEA", "GOOGLE CLOUD", "GOOGLE")
        names("SQUAREDEAL BUDAPEST") shouldBe listOf("SQUAREDEAL BUDAPEST", "SQUAREDEAL")
    }

    @Test
    fun `a card charge is remembered by the merchant behind the processor's prefix, without a changing order reference`() {
        CardMerchant.merchant("BARION *EXAMPLESHOP") shouldBe "EXAMPLESHOP"
        CardMerchant.merchant("PayPal * Examplestore") shouldBe "Examplestore"
        CardMerchant.merchant("AMZN Mktp DE*1A2B3C4D5") shouldBe "AMZN Mktp"
        CardMerchant.merchant("Examplehost.com") shouldBe "Examplehost.com"
    }
}
