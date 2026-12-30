package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceKeys
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class InvoiceKeysTest {
    @Test
    fun `the printed and the NAV form of the same tax number and number give the same key`() {
        val printed = InvoiceKeys.dedupeKey(InvoiceDirection.INBOUND, "HK 2026/77", "11111111-2-42", null, "Hosting Kft.")
        val nav = InvoiceKeys.dedupeKey(InvoiceDirection.INBOUND, "HK2026/77", "11111111", null, "HOSTING KFT")

        printed shouldBe "INBOUND|11111111|HK2026/77"
        nav shouldBe printed
    }

    @Test
    fun `a foreign supplier is keyed by its EU VAT number, and nothing is keyed without an invoice number`() {
        InvoiceKeys.dedupeKey(InvoiceDirection.INBOUND, "INV-1", null, "IE 1234567X", "Google") shouldBe "INBOUND|IE1234567X|INV-1"
        InvoiceKeys.dedupeKey(InvoiceDirection.INBOUND, null, "11111111-2-42", null, null) shouldBe null
    }
}
