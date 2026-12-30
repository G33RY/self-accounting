package hu.gergoimre.selfaccounting.app.invoice

import hu.gergoimre.selfaccounting.app.invoice.api.CheckContext
import hu.gergoimre.selfaccounting.app.invoice.api.CheckLevel
import hu.gergoimre.selfaccounting.app.invoice.api.ExtractionMeta
import hu.gergoimre.selfaccounting.app.invoice.api.FieldSource
import hu.gergoimre.selfaccounting.app.invoice.api.Invoice
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceChecks
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceDirection
import hu.gergoimre.selfaccounting.app.invoice.api.NavOperation
import hu.gergoimre.selfaccounting.app.invoice.api.NavReport
import hu.gergoimre.selfaccounting.app.invoice.api.OwnNumbers
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime

class InvoiceChecksTest {
    private val today = LocalDate.parse("2026-12-27")
    private val ctx = CheckContext(today, own = OwnNumbers("15789934-2-51", null), matchingPayment = null)

    private fun codes(i: Invoice) = InvoiceChecks.run(i, ctx).filter { it.failed }.map { it.code }

    @Test
    fun `a correct invoice fails no check`() {
        codes(storedPurchase()).shouldBeEmpty()
    }

    @Test
    fun `sums that do not add up block, beyond one forint of rounding`() {
        codes(storedPurchase().copy(grossAmount = bd(12_701))).shouldBeEmpty()
        codes(storedPurchase().copy(grossAmount = bd(12_800), lines = listOf(storedLine("10000", "2700")))) shouldContainExactlyInAnyOrder
            listOf("NET_PLUS_VAT_NOT_GROSS", "LINES_DO_NOT_ADD_UP")
        codes(storedPurchase().copy(vatAmount = bd(2_000), grossAmount = bd(12_000), lines = listOf(storedLine("10000", "2000")))) shouldBe
            listOf("LINE_VAT_NOT_RATE_TIMES_NET")
    }

    @Test
    fun `an EU goods line holds the Hungarian rate the buyer self-assesses at, with no VAT on the invoice`() {
        // Áfa tv. 19. § a): the supplier charges no VAT; the rate on the line is the one the owner self-assesses at.
        val goods = storedLine("10000", "0").copy(vatTreatment = VatTreatment.EU_GOODS_PURCHASE)

        codes(storedPurchase().copy(vatAmount = bd(0), grossAmount = bd(10_000), lines = listOf(goods))).shouldBeEmpty()
    }

    @Test
    fun `an EU goods line without the Hungarian rate of its goods blocks on its rate field`() {
        // The supplier's invoice has no rate; the acquisition is self-assessed at the goods' Hungarian rate (Áfa tv. 82. §).
        val goods = storedLine("10000", "0").copy(vatRate = null, vatTreatment = VatTreatment.EU_GOODS_PURCHASE)

        val check =
            InvoiceChecks
                .run(storedPurchase().copy(vatAmount = bd(0), grossAmount = bd(10_000), lines = listOf(goods)), ctx)
                .single { it.failed }

        check.code shouldBe "ACQUISITION_RATE_MISSING"
        check.field shouldBe "lines[0].vatRate"
        check.level shouldBe CheckLevel.BLOCKING
    }

    @Test
    fun `the line field of a line check is 0-based`() {
        val check =
            InvoiceChecks
                .run(
                    storedPurchase().copy(vatAmount = bd(2_000), grossAmount = bd(12_000), lines = listOf(storedLine("10000", "2000"))),
                    ctx,
                ).single {
                    it.failed
                }

        check.field shouldBe "lines[0].vatAmount"
        check.level shouldBe CheckLevel.BLOCKING
    }

    @Test
    fun `a bad check digit, a future date and a due date before issue block`() {
        codes(storedPurchase().copy(supplierTaxNumber = "10773382-2-44")) shouldBe listOf("HU_TAX_NUMBER_CHECKSUM")
        codes(
            storedPurchase().copy(issueDate = today.plusDays(2), deliveryDate = today.plusDays(2), paymentDueDate = today.plusDays(10)),
        ) shouldBe
            listOf("DATE_IN_FUTURE", "DATE_IN_FUTURE")
        codes(storedPurchase().copy(paymentDueDate = LocalDate.parse("2026-11-30"))) shouldBe listOf("DUE_BEFORE_ISSUE")
    }

    @Test
    fun `a storno or modification repeating its original's due date is not blocked for it`() {
        // A storno mirrors its original (NAV EN p.177), its due date included: it is earlier than the
        // storno's own issue date, and the owner cannot change what the supplier reported.
        listOf(NavOperation.STORNO, NavOperation.MODIFY).forEach { operation ->
            val member =
                storedPurchase().copy(
                    paymentDueDate = LocalDate.parse("2026-11-30"),
                    nav = NavReport(null, operation, "SZ-1", 1, null),
                )
            codes(member).shouldBeEmpty()
        }
    }

    @Test
    fun `an invoice on the wrong side of the owner blocks`() {
        codes(storedPurchase().copy(customerTaxNumber = "10773381-2-44")) shouldBe listOf("NOT_ADDRESSED_TO_OWNER")
        codes(storedPurchase().copy(supplierTaxNumber = "15789934-2-51")) shouldBe listOf("OWN_NUMBER_ON_SELLER_SIDE")
        codes(storedPurchase().copy(direction = InvoiceDirection.OUTBOUND)) shouldBe listOf("OUTBOUND_NOT_FROM_OWNER")
        codes(storedPurchase().copy(customerTaxNumber = null)) shouldBe listOf("BUYER_TAX_NUMBER_MISSING")
    }

    @Test
    fun `the owner is recognised by the HU közösségi adószám as well as by the adószám`() {
        codes(storedPurchase().copy(customerTaxNumber = null, customerEuVatNumber = "HU15789934")).shouldBeEmpty()
        codes(storedPurchase().copy(customerTaxNumber = null, customerEuVatNumber = "HU10773381")) shouldBe listOf("NOT_ADDRESSED_TO_OWNER")
    }

    @Test
    fun `an unknown currency blocks, and more decimals than the currency has warn`() {
        codes(storedPurchase().copy(currency = "XYZ")) shouldBe listOf("CURRENCY_NOT_ISO")
        // ISO 4217 gives the forint two minor digits, so fillér amounts are fine.
        codes(
            storedPurchase().copy(
                netAmount = BigDecimal("10000.50"),
                grossAmount = BigDecimal("12700.50"),
                lines = listOf(storedLine("10000.50", "2700")),
            ),
        ).shouldBeEmpty()
        codes(
            storedPurchase().copy(
                netAmount = BigDecimal("10000.505"),
                grossAmount = BigDecimal("12700.505"),
                lines = listOf(storedLine("10000.505", "2700")),
            ),
        ) shouldBe
            listOf("AMOUNT_PRECISION", "AMOUNT_PRECISION")
    }

    @Test
    fun `Claude's doubts are raised until the owner fills the field in`() {
        val doubted =
            storedPurchase().copy(
                extractionMeta =
                    ExtractionMeta(
                        confidence = mapOf("invoiceNumber" to BigDecimal("0.55")),
                        unreadable = listOf("paymentDueDate"),
                    ),
                claudeValues = mapOf("invoiceNumber" to "H-1"),
                fieldSources = mapOf("invoiceNumber" to FieldSource.CLAUDE, "paymentDueDate" to FieldSource.CLAUDE),
            )
        codes(doubted) shouldContainExactlyInAnyOrder listOf("UNREADABLE", "LOW_CONFIDENCE")

        codes(
            doubted.copy(fieldSources = mapOf("invoiceNumber" to FieldSource.OWNER, "paymentDueDate" to FieldSource.OWNER)),
        ).shouldBeEmpty()
    }

    @Test
    fun `NAV's value is used for amounts and tax numbers, and other differences ask for a look`() {
        val checks =
            InvoiceChecks.run(
                storedPurchase().copy(
                    navValues =
                        mapOf(
                            "grossAmount" to "12700",
                            "supplierTaxNumber" to "10773381-2-44",
                            "supplierName" to "Hosting Kft.",
                            "invoiceNumber" to "H-1",
                        ),
                    claudeValues =
                        mapOf(
                            "grossAmount" to "12070",
                            "supplierTaxNumber" to "10773381244",
                            "supplierName" to "HOSTING KFT",
                            "invoiceNumber" to "H-7",
                        ),
                ),
                ctx,
            )

        checks.map { it.code to it.level } shouldContainExactlyInAnyOrder
            listOf(
                "NAV_VALUE_USED" to CheckLevel.INFO,
                "DIFFERS_FROM_NAV" to CheckLevel.WARNING,
            )
        checks.single { it.code == "NAV_VALUE_USED" }.field shouldBe "grossAmount"
        checks.single { it.code == "DIFFERS_FROM_NAV" }.field shouldBe "invoiceNumber"
    }

    // The owner's words: "after the owner overrides a value it still says 'NAV's value is used'".
    @Test
    fun `a value the owner set is theirs, so no note compares the reading with NAV for it`() {
        val checks =
            InvoiceChecks.run(
                storedPurchase().copy(
                    navValues = mapOf("grossAmount" to "12700", "invoiceNumber" to "H-1"),
                    claudeValues = mapOf("grossAmount" to "12070", "invoiceNumber" to "H-7"),
                    fieldSources = mapOf("grossAmount" to FieldSource.OWNER, "invoiceNumber" to FieldSource.OWNER),
                ),
                ctx,
            )

        checks.filter { it.code == "NAV_VALUE_USED" || it.code == "DIFFERS_FROM_NAV" }.shouldBeEmpty()
    }
}
