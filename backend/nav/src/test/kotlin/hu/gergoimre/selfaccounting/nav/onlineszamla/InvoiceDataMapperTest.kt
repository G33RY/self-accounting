package hu.gergoimre.selfaccounting.nav.onlineszamla

import hu.gergoimre.selfaccounting.nav.Samples
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.util.zip.GZIPOutputStream

class InvoiceDataMapperTest {
    private fun project(
        sample: String,
        direction: InvoiceDirection = InvoiceDirection.OUTBOUND,
    ): NavInvoice {
        val data = InvoiceDataCodec.decode(Samples.bytes(sample), compressed = false)
        return InvoiceDataMapper.toNavInvoices(data, direction).single()
    }

    @Test
    fun `EUR invoice to a German business keeps its EU VAT number, FX rate and KBAET exemption (NAV sample Tagorszagi devizas szamla)`() {
        val invoice = project("data-tagorszagi-devizas-szamla.xml")

        invoice.invoiceNumber shouldBe "2021/00345"
        invoice.issueDate shouldBe LocalDate.of(2021, 5, 15)
        invoice.deliveryDate shouldBe LocalDate.of(2021, 5, 10)
        invoice.paymentDate shouldBe LocalDate.of(2021, 5, 30)
        invoice.paymentMethod shouldBe PaymentMethod.TRANSFER
        invoice.category shouldBe InvoiceCategory.NORMAL
        invoice.currency shouldBe "EUR"
        invoice.exchangeRate shouldBeEqualComparingTo BigDecimal("310.00")
        invoice.supplier.taxNumber shouldBe HuTaxNumber("99999999", "2", "41")
        invoice.supplier.communityVatNumber shouldBe "HU99999999"
        invoice.supplier.address.countryCode shouldBe "HU"
        val customer = invoice.customer!!
        customer.vatStatus shouldBe CustomerVatStatus.OTHER
        customer.communityVatNumber shouldBe "DE888888888"
        customer.taxNumber.shouldBeNull()
        customer.address!!.countryCode shouldBe "DE"
        invoice.lines shouldHaveSize 3
        val first = invoice.lines.first()
        first.nature shouldBe LineNature.PRODUCT
        val amounts = first.amounts.shouldBeInstanceOf<LineAmounts.Normal>()
        amounts.vatRate shouldBe VatRate.Exemption("KBAET", "Áfa tv. 89. §")
        amounts.netAmount shouldBeEqualComparingTo BigDecimal("3000.00")
        amounts.netAmountHuf shouldBeEqualComparingTo BigDecimal("930000.00")
        val summary = invoice.summary.byVatRate.single()
        summary.vatRate shouldBe VatRate.Exemption("KBAET", "Áfa tv. 89. §")
        summary.netAmountHuf shouldBeEqualComparingTo BigDecimal("5927200.00")
        invoice.summary.grossAmount!! shouldBeEqualComparingTo BigDecimal("19120.40")
        invoice.modification.shouldBeNull()
    }

    @Test
    fun `mixed-VAT invoice keeps each line's rate, exemption or out-of-scope case (NAV sample Belfoldi ertekesites tobb AFA tipus)`() {
        val invoice = project("data-belfoldi-ertekesites-tobb-afa-tipus.xml")

        val rates = invoice.lines.map { (it.amounts as LineAmounts.Normal).vatRate }
        rates[3] shouldBe VatRate.Percentage(BigDecimal("0.18"))
        rates[6].shouldBeInstanceOf<VatRate.Exemption>().case shouldBe "TAM"
        rates[7] shouldBe VatRate.Percentage(BigDecimal("0.27"))
        rates[8].shouldBeInstanceOf<VatRate.OutOfScope>().case shouldBe "ATK"
        invoice.lines.map { it.nature }.distinct() shouldContainExactly listOf(LineNature.PRODUCT, LineNature.SERVICE, LineNature.OTHER)
        val customer = invoice.customer!!
        customer.vatStatus shouldBe CustomerVatStatus.DOMESTIC
        customer.taxNumber!!.taxpayerId shouldBe "99887764"
        invoice.summary.netAmountHuf!! shouldBeEqualComparingTo BigDecimal("2980000.00")
        invoice.summary.byVatRate
            .map { it.vatRate }
            .filterIsInstance<VatRate.Percentage>()
            .map { it.rate.toPlainString() } shouldContainExactly listOf("0.05", "0.18", "0.27")
    }

    @Test
    fun `simplified invoice carries VAT content and gross amounts only (NAV sample Belfoldi egyszerusitett szamla)`() {
        val invoice = project("data-belfoldi-egyszerusitett-szamla.xml")

        invoice.category shouldBe InvoiceCategory.SIMPLIFIED
        val line =
            invoice.lines
                .first()
                .amounts
                .shouldBeInstanceOf<LineAmounts.Simplified>()
        line.vatRate shouldBe VatRate.Content(BigDecimal("0.2126"))
        line.grossAmountHuf shouldBeEqualComparingTo BigDecimal("10000")
        invoice.summary.byVatRate.shouldBeEmpty()
        invoice.summary.simplified shouldHaveSize 3
        invoice.summary.netAmount.shouldBeNull()
        invoice.summary.grossAmountHuf!! shouldBeEqualComparingTo BigDecimal("33000")
    }

    @Test
    fun `modification document links to the original invoice and its new line (NAV sample Modositas es ervenytelenites 1)`() {
        val invoice = project("data-modositas-es-ervenytelenites-1.xml")

        invoice.modification shouldBe ModificationReference("ZZZ000001", modifyWithoutMaster = false, modificationIndex = 1)
        invoice.lines.single().modificationReference shouldBe LineModificationReference(6, LineOperation.CREATE)
        (invoice.lines.single().amounts as LineAmounts.Normal).netAmountHuf shouldBeEqualComparingTo BigDecimal("-2200000")
        invoice.summary.grossAmountHuf!! shouldBeEqualComparingTo BigDecimal("-2794000")
    }

    @Test
    fun `amounts compare equal whether NAV returns them with or without trailing zeros`() {
        val sent = Samples.text("data-tagorszagi-devizas-szamla.xml")
        val storedByNav = sent.replace(Regex("(>-?[0-9]+)\\.0+<"), "$1<")

        val fromNav =
            InvoiceDataMapper
                .toNavInvoices(InvoiceDataCodec.decode(storedByNav.toByteArray(), compressed = false), InvoiceDirection.OUTBOUND)
                .single()

        (storedByNav != sent) shouldBe true
        fromNav shouldBe project("data-tagorszagi-devizas-szamla.xml")
        fromNav.exchangeRate.toPlainString() shouldBe "310"
    }

    @Test
    fun `gzip-compressed invoice data decodes to the same invoice`() {
        val plain = Samples.bytes("data-tagorszagi-devizas-szamla.xml")
        val gzipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(plain) } }.toByteArray()

        val fromGzip =
            InvoiceDataMapper
                .toNavInvoices(InvoiceDataCodec.decode(gzipped, compressed = true), InvoiceDirection.INBOUND)
                .single()

        fromGzip shouldBe project("data-tagorszagi-devizas-szamla.xml", InvoiceDirection.INBOUND)
    }

    @Test
    fun `NAV's own samples pass invoiceData_xsd validation and a broken document does not`() {
        listOf(
            "data-tagorszagi-devizas-szamla.xml",
            "data-belfoldi-egyszerusitett-szamla.xml",
            "data-belfoldi-ertekesites-tobb-afa-tipus.xml",
            "data-modositas-es-ervenytelenites-1.xml",
        ).forEach { InvoiceDataCodec.schemaViolations(Samples.bytes(it)).shouldBeEmpty() }

        val broken =
            Samples
                .text("data-tagorszagi-devizas-szamla.xml")
                .replace("<currencyCode>EUR</currencyCode>", "<currencyCode>EURO</currencyCode>")
        InvoiceDataCodec.schemaViolations(broken.toByteArray()).shouldNotBeEmpty()
    }

    @Test
    fun `re-encoding a decoded invoice round-trips`() {
        val data = InvoiceDataCodec.decode(Samples.bytes("data-tagorszagi-devizas-szamla.xml"), compressed = false)
        val encoded = InvoiceDataCodec.encode(data)

        InvoiceDataCodec.schemaViolations(encoded).shouldBeEmpty()
        InvoiceDataMapper.toNavInvoices(InvoiceDataCodec.decode(encoded, compressed = false), InvoiceDirection.OUTBOUND).single() shouldBe
            project("data-tagorszagi-devizas-szamla.xml")
    }
}
