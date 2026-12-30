package hu.gergoimre.selfaccounting.core.classify

import hu.gergoimre.selfaccounting.core.Books
import hu.gergoimre.selfaccounting.core.Books.OWN
import hu.gergoimre.selfaccounting.core.Books.domesticSale
import hu.gergoimre.selfaccounting.core.Books.invoice
import hu.gergoimre.selfaccounting.core.Books.item
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection.INBOUND
import hu.gergoimre.selfaccounting.core.classify.InvoiceDirection.OUTBOUND
import hu.gergoimre.selfaccounting.core.fx.FxConverter
import hu.gergoimre.selfaccounting.core.fx.MnbRateSeries
import hu.gergoimre.selfaccounting.core.fx.VatFxElection
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import org.junit.jupiter.api.Test

class InvoiceClassifierTest {
    private val classifier = InvoiceClassifier(OWN, RuleBook.DEFAULT)
    private val none = SupplierMemory.EMPTY

    /** The issue codes, after checking that each issue renders from both catalogs. */
    private fun codes(invoice: ClassifiedInvoice) = invoice.issues.onEach { it.hu() }.map { it.code }

    private fun decision(
        key: String,
        treatment: VatTreatment,
    ) = SupplierDecision(
        key,
        inboundTreatment = treatment.takeIf { it.name.endsWith("_PURCHASE") || it == VatTreatment.UNSUPPORTED },
        outboundTreatment = treatment.takeIf { it.name.endsWith("_SALE") || it == VatTreatment.UNSUPPORTED },
        decidedBy = "owner",
        decidedOn = d("2026-11-20"),
    )

    private val aiSupplier =
        invoice(
            "AI-1001",
            INBOUND,
            "Example AI Ireland Ltd",
            "IE",
            listOf(item("20.00")),
            currency = "USD",
        ).copy(
            partnerCommunityVatNumber = "IE 1234567X",
        )

    @Test
    fun `a Hungarian supplier's 27 percent invoice in our name is a deductible domestic purchase`() {
        val result =
            classifier.classify(
                invoice(
                    "SH-1",
                    INBOUND,
                    "Example Shop Kft.",
                    "HU",
                    listOf(item("6543", "1767", "0.27")),
                ).copy(partnerHuTaxNumber = "11111111-2-42"),
                none,
            )

        result.item("1").treatment shouldBe VatTreatment.DOMESTIC_PURCHASE
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `a VAT rate the invoice year's rule book does not list blocks the item`() {
        val without18 = Books.ruleBookWithRates(2026, "0.05", "0.27")
        val result =
            InvoiceClassifier(OWN, without18).classify(
                invoice("SH-18", INBOUND, "Example Shop Kft.", "HU", listOf(item("1000", "180", "0.18")))
                    .copy(partnerHuTaxNumber = "11111111-2-42"),
                none,
            )

        result.item("1").treatment shouldBe VatTreatment.UNSUPPORTED
        codes(result) shouldBe listOf("VAT_RATE_UNSUPPORTED")
    }

    @Test
    fun `a VAT-rated invoice in a year without a rule book blocks instead of assuming that year's rates`() {
        val result =
            classifier.classify(
                invoice("SH-25", INBOUND, "Example Shop Kft.", "HU", listOf(item("1000", "270", "0.27")), issue = "2025-11-02")
                    .copy(partnerHuTaxNumber = "11111111-2-42"),
                none,
            )

        result.item("1").treatment shouldBe VatTreatment.UNSUPPORTED
        codes(result) shouldBe listOf("RULES_MISSING")
        result.issues.single().message shouldContain "no rule book for 2025"
    }

    @Test
    fun `input VAT on an invoice without our tax number blocks until the invoice is corrected`() {
        val result =
            classifier.classify(
                invoice(
                    "SH-2",
                    INBOUND,
                    "Example Shop Kft.",
                    "HU",
                    listOf(item("6543", "1767", "0.27")),
                ).copy(ownTaxNumbersOnInvoice = emptySet()),
                none,
            )

        result.item("1").treatment shouldBe VatTreatment.DOMESTIC_PURCHASE
        codes(result) shouldBe listOf("OWN_TAX_NUMBER_MISSING")
        result.isBlocked shouldBe true
    }

    @Test
    fun `a purchase whose VAT is not net times rate blocks until it is settled`() {
        val result = classifier.classify(invoice("SH-3", INBOUND, "Example Shop Kft.", "HU", listOf(item("1000", "300", "0.27"))), none)

        codes(result) shouldBe listOf("VAT_AMOUNT_MISMATCH")
        result.issues.single().hu() shouldContain "ez eltér a nettó"
        result.isBlocked shouldBe true
    }

    @Test
    fun `a purchase line with 0 VAT at 27 percent blocks`() {
        val result = classifier.classify(invoice("SH-4", INBOUND, "Example Shop Kft.", "HU", listOf(item("10000", "0", "0.27"))), none)

        codes(result) shouldBe listOf("VAT_AMOUNT_MISMATCH")
        result.isBlocked shouldBe true
    }

    @Test
    fun `a sale whose VAT is not net times rate is shown but does not block`() {
        val result = classifier.classify(domesticSale().copy(items = listOf(item("10000", "0", "0.27"))), none)

        codes(result) shouldBe listOf("VAT_AMOUNT_MISMATCH")
        result.isBlocked shouldBe false
    }

    @Test
    fun `an alanyi adómentes supplier's invoice has nothing to deduct`() {
        val result = classifier.classify(invoice("BT-7", INBOUND, "Example Bt.", "HU", listOf(item("15000", exemption = "AAM"))), none)

        result.item("1").treatment shouldBe VatTreatment.NO_VAT_PURCHASE
        result.isBlocked shouldBe false
    }

    @Test
    fun `a Hungarian invoice with no VAT and no exemption code is a question, suggested as no-VAT purchase`() {
        val result = classifier.classify(invoice("BT-8", INBOUND, "Example Bt.", "HU", listOf(item("15000"))), none)

        result.item("1").treatment shouldBe VatTreatment.UNSUPPORTED
        result.item("1").suggestion shouldBe VatTreatment.NO_VAT_PURCHASE
        codes(result) shouldBe listOf("VAT_CASE_MISSING")
    }

    @Test
    fun `an EU service invoiced to our community VAT number without VAT is self-assessed`() {
        val result = classifier.classify(aiSupplier, none)

        result.item("1").treatment shouldBe VatTreatment.EU_SERVICE_PURCHASE
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `an EU service invoice without our community VAT number blocks until the owner decides once for the supplier`() {
        val withoutOurNumber = aiSupplier.copy(ownTaxNumbersOnInvoice = emptySet())

        val asked = classifier.classify(withoutOurNumber, none)
        asked.item("1").treatment shouldBe VatTreatment.UNSUPPORTED
        asked.item("1").needsDecision shouldBe true
        asked.item("1").suggestion shouldBe VatTreatment.EU_SERVICE_PURCHASE
        codes(asked) shouldBe listOf("OWN_EU_VAT_NUMBER_NOT_ON_INVOICE")

        val memory = SupplierMemory(listOf(decision(PartnerKeys.communityVatNumber("IE1234567X"), VatTreatment.EU_SERVICE_PURCHASE)))
        val answered = classifier.classify(withoutOurNumber, memory)
        answered.item("1").treatment shouldBe VatTreatment.EU_SERVICE_PURCHASE
        answered.isBlocked shouldBe false
    }

    @Test
    fun `a supplier memory does not override a case the invoice itself decides`() {
        val memory = SupplierMemory(listOf(decision(PartnerKeys.name("Example AI Ireland"), VatTreatment.NO_VAT_PURCHASE)))

        classifier.classify(aiSupplier, memory).item("1").treatment shouldBe VatTreatment.EU_SERVICE_PURCHASE
    }

    @Test
    fun `foreign VAT charged by an EU supplier is never deducted and blocks with the self-assessment question`() {
        val irishVat = aiSupplier.copy(foreignVatCharged = true, items = listOf(item("20.00", "4.60")))

        val result = classifier.classify(irishVat, none)

        result.item("1").treatment shouldBe VatTreatment.NO_VAT_PURCHASE
        result.item("1").suggestion shouldBe VatTreatment.EU_SERVICE_PURCHASE
        codes(result) shouldBe listOf("FOREIGN_VAT_CHARGED")
    }

    @Test
    fun `goods from an EU supplier invoiced to our community VAT number without VAT are an intra-Community acquisition we self-assess`() {
        val goods = aiSupplier.copy(items = listOf(item("20.00", rate = "0.27", kind = SupplyKind.GOODS)))

        val result = classifier.classify(goods, none)

        result.item("1").treatment shouldBe VatTreatment.EU_GOODS_PURCHASE
        result.item("1").basis.english shouldContain "VAT Act § 19 a)"
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `EU goods without our community VAT number on the invoice wait for the owner, suggested as an acquisition`() {
        val goods = aiSupplier.copy(ownTaxNumbersOnInvoice = emptySet(), items = listOf(item("20.00", kind = SupplyKind.GOODS)))

        val asked = classifier.classify(goods, none)

        asked.item("1").treatment shouldBe VatTreatment.UNSUPPORTED
        asked.item("1").needsDecision shouldBe true
        asked.item("1").suggestion shouldBe VatTreatment.EU_GOODS_PURCHASE
        codes(asked) shouldBe listOf("OWN_EU_VAT_NUMBER_NOT_ON_INVOICE")
    }

    @Test
    fun `an EU supplier's line of unknown kind is asked, suggested as a service`() {
        val unknown = aiSupplier.copy(items = listOf(item("20.00", kind = SupplyKind.UNKNOWN)))

        classifier.classify(unknown, none).item("1").suggestion shouldBe VatTreatment.EU_SERVICE_PURCHASE
    }

    @Test
    fun `goods from outside the EU have no VAT on their invoice, the import VAT is deducted from the customs decision`() {
        val result =
            classifier.classify(
                invoice("CN-7", INBOUND, "Example Trading Ltd", "CN", listOf(item("80.00", kind = SupplyKind.GOODS)), currency = "USD"),
                none,
            )

        result.item("1").treatment shouldBe VatTreatment.NO_VAT_PURCHASE
        result.item("1").basis.english shouldContain "§ 155"
        result.isBlocked shouldBe false
        codes(result) shouldBe listOf("IMPORT_CUSTOMS_DECISION_NEEDED")
    }

    @Test
    fun `a service from outside the EU is self-assessed without an A60 line`() {
        val result =
            classifier.classify(
                invoice("US-9", INBOUND, "Example Cloud Inc.", "US", listOf(item("12.00")), currency = "USD"),
                none,
            )

        result.item("1").treatment shouldBe VatTreatment.NON_EU_SERVICE_PURCHASE
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `an invoice whose supplier country is unknown is a question`() {
        val result = classifier.classify(invoice("X-1", INBOUND, "Somebody", null, listOf(item("10"))), none)

        codes(result) shouldBe listOf("PARTNER_COUNTRY_UNKNOWN")
    }

    @Test
    fun `our domestic 27 percent sale is a domestic sale`() {
        val result = classifier.classify(domesticSale(), none)

        result.item("1").treatment shouldBe VatTreatment.DOMESTIC_SALE
        result.issues.shouldBeEmpty()
    }

    @Test
    fun `a service to an EU business is reverse charged and needs the customer's VAT number`() {
        val withNumber =
            invoice(
                "EV-2026-002",
                OUTBOUND,
                "Example GmbH",
                "DE",
                listOf(item("1000.00")),
                currency = "EUR",
            ).copy(
                partnerCommunityVatNumber = "DE123456789",
                customerVatStatus = CustomerVatStatus.OTHER,
            )

        classifier.classify(withNumber, none).item("1").treatment shouldBe VatTreatment.EU_B2B_SERVICE_SALE
        codes(classifier.classify(withNumber.copy(partnerCommunityVatNumber = null), none)) shouldBe listOf("PARTNER_EU_VAT_NUMBER_MISSING")
    }

    @Test
    fun `a service to a business outside the EU goes to row 91 only`() {
        val result =
            classifier.classify(
                invoice(
                    "EV-2026-003",
                    OUTBOUND,
                    "Example LLC",
                    "US",
                    listOf(item("800.00")),
                    currency = "USD",
                ).copy(
                    customerVatStatus = CustomerVatStatus.OTHER,
                ),
                none,
            )

        result.item("1").treatment shouldBe VatTreatment.NON_EU_SERVICE_SALE
        result.isBlocked shouldBe false
    }

    @Test
    fun `sales the app cannot file block instead of guessing`() {
        val foreignPrivate =
            invoice(
                "EV-4",
                OUTBOUND,
                "Jane Doe",
                "DE",
                listOf(item("100")),
                currency = "EUR",
            ).copy(customerVatStatus = CustomerVatStatus.PRIVATE_PERSON)
        val huVatAbroad =
            invoice(
                "EV-5",
                OUTBOUND,
                "Example GmbH",
                "DE",
                listOf(item("100", "27", "0.27")),
            ).copy(
                partnerCommunityVatNumber = "DE123456789",
                customerVatStatus = CustomerVatStatus.OTHER,
            )
        val reverse = domesticSale().copy(items = listOf(item("100").copy(domesticReverseCharge = true)))

        codes(classifier.classify(foreignPrivate, none)) shouldBe listOf("FOREIGN_B2C_SALE")
        codes(classifier.classify(huVatAbroad, none)) shouldBe listOf("HU_VAT_ON_FOREIGN_SALE")
        codes(classifier.classify(reverse, none)) shouldBe listOf("DOMESTIC_REVERSE_CHARGE")
    }

    // Never guess: a domestic line needs its VAT rate, also when the owner's answer made it domestic.
    @Test
    fun `a sale the owner calls domestic but whose VAT has no rate blocks instead of becoming a 0 percent line`() {
        val vatWithoutRate =
            invoice("EV-6", OUTBOUND, "Example GmbH", "DE", listOf(item("100", "27")))
                .copy(partnerCommunityVatNumber = "DE123456789", customerVatStatus = CustomerVatStatus.OTHER)
        codes(classifier.classify(vatWithoutRate, none)) shouldBe listOf("HU_VAT_ON_FOREIGN_SALE")
        val memory = SupplierMemory(listOf(decision(PartnerKeys.name("Example GmbH"), VatTreatment.DOMESTIC_SALE)))
        val answered = classifier.classify(vatWithoutRate, memory)
        answered.item("1").treatment shouldBe VatTreatment.DOMESTIC_SALE

        val build = VatLines.convert(answered, FxConverter(MnbRateSeries(emptyList()), VatFxElection.MNB), memory, RuleBook.DEFAULT)

        build.lines.shouldBeEmpty()
        build.issues.onEach { it.hu() }.map { it.code to it.blocking } shouldBe listOf("VAT_RATE_MISSING" to true)
    }

    @Test
    fun `a remembered treatment that does not fit the invoice direction is rejected`() {
        val corrupt =
            SupplierDecision(
                PartnerKeys.name("Example Client"),
                outboundTreatment = VatTreatment.EU_SERVICE_PURCHASE,
                decidedBy = "owner",
                decidedOn = d("2026-11-20"),
            )
        val memory = SupplierMemory(listOf(corrupt))

        codes(classifier.classify(domesticSale(), memory)) shouldBe listOf("SUPPLIER_DECISION_INVALID")
    }

    @Test
    fun `a self-assessed EU service becomes a 27 percent VAT line with the supplier's normalised VAT number`() {
        val classified = classifier.classify(aiSupplier, none)

        val line = VatLines.build(classified, classified.item("1"), huf(7_400), huf(0), RuleBook.DEFAULT)

        line.treatment shouldBe VatTreatment.EU_SERVICE_PURCHASE
        line.rate shouldBe bd("0.27")
        line.counterpartyEuVatNumber shouldBe "IE1234567X"
        line.id shouldBe "inv-AI-1001/1"
    }

    @Test
    fun `a self-assessed line's note cites the general rate the English way in English and quotes no rule-book source`() {
        val classified = classifier.classify(aiSupplier, none)

        val note = VatLines.build(classified, classified.item("1"), huf(7_400), huf(0), RuleBook.DEFAULT).note!!

        note.english shouldEndWith "(self-assessed at the general rate, VAT Act § 82 (1))"
        note.hu() shouldEndWith "(fordított adózás az általános adókulccsal, Áfa tv. 82. § (1))"
        note.params.keys shouldNotContain "source"
    }
}

class NameKeyTest {
    @Test
    fun `the same company written differently gets the same key`() {
        NameKey.of("EXAMPLE CLIENT KFT.") shouldBe "EXAMPLE CLIENT"
        NameKey.of("Example Client Kft") shouldBe "EXAMPLE CLIENT"
        NameKey.of("example-client") shouldBe "EXAMPLE CLIENT"
    }

    @Test
    fun `accents are folded and only trailing legal forms are dropped`() {
        NameKey.of("Árvíztűrő Tükörfúrógép Bt.") shouldBe "ARVIZTURO TUKORFUROGEP"
        NameKey.of("Example AI Ireland Ltd") shouldBe "EXAMPLE AI IRELAND"
        NameKey.of("KFT") shouldBe "KFT"
    }

    @Test
    fun `a Greek VAT number with the EL prefix belongs to Greece`() {
        EuMemberStates.countryOfVatNumber("EL 123456789") shouldBe "GR"
        EuMemberStates.countryOfVatNumber("GB123456789") shouldBe null
    }
}
