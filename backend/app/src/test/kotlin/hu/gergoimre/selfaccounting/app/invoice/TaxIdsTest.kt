package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceKeys
import hu.gergoimre.selfaccounting.app.invoice.api.OwnNumbers
import hu.gergoimre.selfaccounting.app.invoice.api.PrintedTaxIds
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TaxIdsTest {
    @Test
    fun `printed numbers are sorted by shape`() {
        PrintedTaxIds.kind("15789934-2-51") shouldBe PrintedTaxIds.Kind.HU_TAX_NUMBER
        PrintedTaxIds.kind("15789934251") shouldBe PrintedTaxIds.Kind.HU_TAX_NUMBER
        PrintedTaxIds.kind("15789934") shouldBe PrintedTaxIds.Kind.HU_TAX_NUMBER
        PrintedTaxIds.kind("HU12345676") shouldBe PrintedTaxIds.Kind.EU_VAT_NUMBER
        PrintedTaxIds.kind("HU 1234 5676") shouldBe PrintedTaxIds.Kind.EU_VAT_NUMBER
        PrintedTaxIds.kind("IE9876543WX") shouldBe PrintedTaxIds.Kind.EU_VAT_NUMBER
        PrintedTaxIds.kind("DE 123 456 789") shouldBe PrintedTaxIds.Kind.EU_VAT_NUMBER
        PrintedTaxIds.kind("GB123456789") shouldBe PrintedTaxIds.Kind.UNRECOGNISED
        PrintedTaxIds.kind("12-3456789") shouldBe PrintedTaxIds.Kind.UNRECOGNISED
    }

    @Test
    fun `an EU VAT number alone goes to the EU field and leaves the adószám empty`() {
        val routed = PrintedTaxIds.route(listOf("HU12345676"))

        routed.huTaxNumber shouldBe null
        routed.euVatNumber shouldBe "HU12345676"
        routed.taxNumberField shouldBe null
    }

    @Test
    fun `both are kept when both are printed, in any order`() {
        val routed = PrintedTaxIds.route(listOf("HU 15789934", "15789934-2-51"))

        routed.taxNumberField shouldBe "15789934-2-51"
        routed.euVatNumber shouldBe "HU15789934"
    }

    @Test
    fun `a foreign tax id that is neither stays in the tax-number field`() {
        PrintedTaxIds.route(listOf("12-3456789", null, " ")).taxNumberField shouldBe "12-3456789"
    }

    @Test
    fun `the owner's numbers are recognised in either form`() {
        val own = OwnNumbers("15789934-2-51", "")

        own.isOwn("15789934-2-51") shouldBe true
        own.isOwn("15789934") shouldBe true
        own.isOwn("HU15789934") shouldBe true
        own.isOwn("HU 1578 9934") shouldBe true
        own.isOwn("HU10773381") shouldBe false
        own.isOwn("10773381-2-44") shouldBe false
    }

    @Test
    fun `the configured EU VAT number is recognised as the adószám's törzsszám too`() {
        val own = OwnNumbers("", "HU15789934")

        own.isOwn("hu15789934") shouldBe true
        own.isOwn("15789934-2-51") shouldBe true
        own.isOwn(null, "HU15789934") shouldBe true
    }

    @Test
    fun `a Hungarian supplier's HU EU VAT number dedupes with its adószám`() {
        val fromPdf =
            InvoiceKeys.dedupeKey(
                hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection.INBOUND,
                "A-1",
                null,
                "HU10773381",
                "Hosting",
            )
        val fromNav =
            InvoiceKeys.dedupeKey(
                hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection.INBOUND,
                "A-1",
                "10773381-2-44",
                null,
                "Hosting Kft",
            )

        fromPdf shouldBe fromNav
    }
}
