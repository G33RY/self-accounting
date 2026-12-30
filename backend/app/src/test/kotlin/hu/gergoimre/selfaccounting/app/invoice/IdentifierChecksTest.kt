package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.invoice.internal.IdentifierChecks
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class IdentifierChecksTest {
    @Test
    fun `a Hungarian tax number whose eighth digit is the check digit is valid, with or without dashes`() {
        // NAV's own adószám: 1·9 + 5·7 + 7·3 + 8·1 + 9·9 + 9·7 + 3·3 = 226, so the check digit is 4.
        IdentifierChecks.huTaxNumber("15789934-2-51").shouldBeNull()
        IdentifierChecks.huTaxNumber("15789934251").shouldBeNull()
        IdentifierChecks.huTaxNumber("15789934").shouldBeNull()
    }

    @Test
    fun `a wrong check digit is a checksum problem`() {
        IdentifierChecks.huTaxNumber("15789935-2-51") shouldBe IdentifierChecks.Problem.CHECKSUM
    }

    @Test
    fun `a malformed tax number is a format problem`() {
        IdentifierChecks.huTaxNumber("1578993-2-51") shouldBe IdentifierChecks.Problem.FORMAT
        IdentifierChecks.huTaxNumber("15789934-6-51") shouldBe IdentifierChecks.Problem.FORMAT
        IdentifierChecks.huTaxNumber("HU15789934") shouldBe IdentifierChecks.Problem.FORMAT
    }

    @Test
    fun `EU VAT numbers are checked against the country's format`() {
        IdentifierChecks.euVatNumber("DE123456789").shouldBeNull()
        IdentifierChecks.euVatNumber("IE 6388047V").shouldBeNull()
        IdentifierChecks.euVatNumber("NL123456789B01").shouldBeNull()
        IdentifierChecks.euVatNumber("DE12345678") shouldBe IdentifierChecks.Problem.FORMAT
        IdentifierChecks.euVatNumber("GR123456789") shouldBe IdentifierChecks.Problem.FORMAT
        IdentifierChecks.euVatNumber("US123456789") shouldBe IdentifierChecks.Problem.FORMAT
    }
}
