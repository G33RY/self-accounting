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
}
