package hu.gergoimre.selfaccounting.core.vat

import hu.gergoimre.platform.core.money.CurrencyCode
import hu.gergoimre.platform.core.money.CurrencyMismatchException
import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.Books
import hu.gergoimre.selfaccounting.core.Fixtures.always
import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.profile.Period
import hu.gergoimre.selfaccounting.core.profile.VatStatus
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class VatEngineTest {
    private val engine = VatEngine(RuleBook.DEFAULT)
    private val november = DateRange(d("2026-11-01"), d("2026-11-30"))
    private val standard = profile(start = d("2026-06-01"))
    private val exempt = profile(start = d("2026-06-01"), vatStatus = always(d("2026-06-01"), VatStatus.SMALL_BUSINESS_EXEMPT))

    private fun line(
        id: String,
        treatment: VatTreatment,
        net: Long,
        vat: Long = 0,
        rate: String = "0.27",
        euVatNumber: String? = null,
        date: String = "2026-11-10",
    ) = VatLine(id, d(date), treatment, huf(net), bd(rate), huf(vat), euVatNumber)

    @Test
    fun `a domestic 27 percent sale less domestic input VAT gives 40 - 4 = 36 thousand payable`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(
                    line("sale", VatTreatment.DOMESTIC_SALE, 120_000, 32_400, date = "2026-11-03"),
                    line("p1", VatTreatment.DOMESTIC_PURCHASE, 6_543, 1_767),
                    line("p2", VatTreatment.DOMESTIC_PURCHASE, 7_265, 1_961),
                ),
            )

        result.row("07").base shouldBe huf(120_000)
        result.row("07").tax shouldBe huf(32_000)
        result.row("66").tax shouldBe huf(4_000)
        result.payable shouldBe huf(28_000)
        result.returnRequired shouldBe true
        result.a60Required shouldBe false
        result.isBlocked shouldBe false
    }

    @Test
    fun `a VAT rate the period year's rule book does not list blocks the period`() {
        val result =
            VatEngine(Books.ruleBookWithRates(2026, "0.05", "0.27")).computePeriod(
                standard,
                november,
                listOf(line("sale", VatTreatment.DOMESTIC_SALE, 100_000, 18_000, rate = "0.18")),
            )

        result.isBlocked shouldBe true
        result.issues.onEach { it.hu() }.map { it.code } shouldContain "VAT_RATE_UNSUPPORTED"
        result.rows.keys.filter { it in setOf("05", "06", "07") } shouldBe emptyList()
    }

    @Test
    fun `a period in a year without a rule book blocks instead of assuming that year's rate rows`() {
        val december2025 = DateRange(d("2025-12-01"), d("2025-12-31"))
        val result =
            engine.computePeriod(
                profile(start = d("2025-06-01")),
                december2025,
                listOf(line("sale", VatTreatment.DOMESTIC_SALE, 100_000, 27_000, date = "2025-12-03")),
            )

        result.isBlocked shouldBe true
        result.issues.onEach { it.hu() }.map { it.code } shouldContain "RULES_MISSING"
    }

    @Test
    fun `a domestic purchase the owner marked 30 percent private deducts only the business 70 percent in row 66`() {
        // The owner's share, never assumed: 100 000 Ft + 27 000 Ft VAT, 70% business use (Áfa tv. 120. §).
        val phone = line("phone", VatTreatment.DOMESTIC_PURCHASE, 100_000, 27_000).copy(deductibleShare = bd("0.7"))
        val sale = line("sale", VatTreatment.DOMESTIC_SALE, 200_000, 54_000, date = "2026-11-03")

        val result = engine.computePeriod(standard, november, listOf(sale, phone))

        result.row("66") shouldBe VatReturnRow("66", huf(100_000), huf(19_000))
        result.row("76").tax shouldBe huf(19_000)
        result.payable shouldBe huf(35_000)
    }

    @Test
    fun `a reverse-charged service half used privately is payable in full in row 18 and half deductible in row 67`() {
        val service = line("saas", VatTreatment.EU_SERVICE_PURCHASE, 100_000, euVatNumber = "IE1234567X").copy(deductibleShare = bd("0.5"))

        val result = engine.computePeriod(standard, november, listOf(service))

        result.row("18").tax shouldBe huf(27_000)
        // 13 500 Ft deductible is 14 thousand in row 67; the balance is row 36 - row 76 on the rounded rows.
        result.row("67").tax shouldBe huf(14_000)
        result.payable shouldBe huf(13_000)
    }

    @Test
    fun `an intra-Community acquisition at 27 percent is payable in row 14, deductible in row 69 and listed on A60 sheet 02`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(line("goods", VatTreatment.EU_GOODS_PURCHASE, 391_500, euVatNumber = "DE123456789")),
            )

        result.row("14") shouldBe VatReturnRow("14", huf(392_000), huf(106_000))
        result.row("69").tax shouldBe huf(106_000)
        result.payable shouldBe huf(0)
        result.carryForward shouldBe huf(0)
        result.a60 shouldBe listOf(A60Line(A60Sheet.GOODS_ACQUIRED, "DE123456789", huf(391_500)))
        result.a60Required shouldBe true
        result.isBlocked shouldBe false
    }

    @Test
    fun `an intra-Community acquisition at 5 or 18 percent is payable in row 12 or 13`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(
                    line("books", VatTreatment.EU_GOODS_PURCHASE, 100_000, rate = "0.05", euVatNumber = "AT U12345678"),
                    line("food", VatTreatment.EU_GOODS_PURCHASE, 100_000, rate = "0.18", euVatNumber = "AT U12345678"),
                ),
            )

        result.row("12").tax shouldBe huf(5_000)
        result.row("13").tax shouldBe huf(18_000)
        result.row("69").tax shouldBe huf(23_000)
        result.a60.single().netHuf shouldBe huf(200_000)
        result.isBlocked shouldBe false
    }

    @Test
    fun `only the owner's deductible share of an acquisition's VAT is deducted in row 69`() {
        val goods = line("goods", VatTreatment.EU_GOODS_PURCHASE, 200_000, euVatNumber = "DE123456789").copy(deductibleShare = bd("0.5"))

        val result = engine.computePeriod(standard, november, listOf(goods))

        result.row("14").tax shouldBe huf(54_000)
        result.row("69").tax shouldBe huf(27_000)
        result.payable shouldBe huf(27_000)
    }

    @Test
    fun `an acquisition while the taxpayer has the small business exemption blocks`() {
        val result =
            engine.computePeriod(
                exempt,
                november,
                listOf(line("goods", VatTreatment.EU_GOODS_PURCHASE, 100_000, euVatNumber = "DE123456789")),
            )

        result.isBlocked shouldBe true
        result.issues.onEach { it.hu() }.map { it.code } shouldContain "EU_GOODS_WHILE_EXEMPT"
    }

    @Test
    fun `import VAT set by the customs authority is deducted in row 70`() {
        val result =
            engine.computePeriod(standard, november, listOf(line("customs", VatTreatment.IMPORT_VAT, 200_000, 54_000)))

        result.row("70") shouldBe VatReturnRow("70", huf(200_000), huf(54_000))
        result.row("76").tax shouldBe huf(54_000)
        result.carryForward shouldBe huf(54_000)
        result.a60Required shouldBe false
        result.isBlocked shouldBe false
    }

    @Test
    fun `a small business exempt taxpayer has no deduction for import VAT and no return for it`() {
        val result =
            engine.computePeriod(exempt, november, listOf(line("customs", VatTreatment.IMPORT_VAT, 200_000, 54_000)))

        result.rows.keys shouldNotContain "70"
        result.returnRequired shouldBe false
    }

    @Test
    fun `a line not converted to forints is refused at the engine's entry`() {
        val unconverted = line("sale", VatTreatment.DOMESTIC_SALE, 0).copy(netHuf = Money(bd(100), CurrencyCode.EUR))

        shouldThrow<CurrencyMismatchException> { engine.computePeriod(standard, november, listOf(unconverted)) }
    }

    @Test
    fun `a standard-VAT month with no transactions still needs a nil return`() {
        val result = engine.computePeriod(standard, november, emptyList())

        result.returnRequired shouldBe true
        result.payable shouldBe huf(0)
        result.row("84").tax shouldBe huf(0)
    }

    @Test
    fun `an EU B2B service sale goes to rows 91 and 92 and to A60 sheet 03`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(line("eu", VatTreatment.EU_B2B_SERVICE_SALE, 1_234_567, euVatNumber = "DE 123456789")),
            )

        result.row("91").base shouldBe huf(1_235_000)
        result.row("92").base shouldBe huf(1_235_000)
        result.a60 shouldBe listOf(A60Line(A60Sheet.SERVICES_SUPPLIED, "DE123456789", huf(1_234_567)))
        result.payable shouldBe huf(0)
    }

    @Test
    fun `a reverse-charged EU service purchase is VAT-neutral for a standard taxpayer and goes to A60 sheet 04`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(line("ai", VatTreatment.EU_SERVICE_PURCHASE, 52_000, euVatNumber = "IE1234567X")),
            )

        result.row("18").tax shouldBe huf(14_000)
        result.row("67").tax shouldBe huf(14_000)
        result.payable shouldBe huf(0)
        result.a60.single().sheet shouldBe A60Sheet.SERVICES_RECEIVED
    }

    @Test
    fun `input VAT above output VAT is carried forward, never refunded`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(line("p", VatTreatment.DOMESTIC_PURCHASE, 100_000, 27_000)),
                carriedForwardClaim = huf(5_000),
            )

        result.payable shouldBe huf(0)
        result.carryForward shouldBe huf(32_000)
        result.row("86").tax shouldBe huf(32_000)
    }

    @Test
    fun `an AAM taxpayer with only domestic sales files no return`() {
        val result = engine.computePeriod(exempt, november, listOf(line("sale", VatTreatment.DOMESTIC_SALE, 200_000)))

        result.returnRequired shouldBe false
        result.isBlocked shouldBe false
    }

    @Test
    fun `an AAM taxpayer with an EU B2B sale only still files the 65 and the A60, with the exempt box ticked`() {
        val result =
            engine.computePeriod(
                exempt,
                november,
                listOf(line("eu", VatTreatment.EU_B2B_SERVICE_SALE, 300_000, euVatNumber = "NL123456789B01")),
            )

        result.returnRequired shouldBe true
        result.a60Required shouldBe true
        result.exemptStatusBox shouldBe true
    }

    @Test
    fun `an AAM taxpayer pays reverse-charged VAT without deducting it`() {
        val result =
            engine.computePeriod(
                exempt,
                november,
                listOf(line("ai", VatTreatment.EU_SERVICE_PURCHASE, 52_000, euVatNumber = "IE1234567X")),
            )

        result.row("18").tax shouldBe huf(14_000)
        result.rows.containsKey("67") shouldBe false
        result.payable shouldBe huf(14_000)
    }

    @Test
    fun `an AAM invoice that charges VAT blocks the period`() {
        val result = engine.computePeriod(exempt, november, listOf(line("sale", VatTreatment.DOMESTIC_SALE, 100_000, 27_000)))

        result.issues.map { it.code } shouldContain "AAM_INVOICE_WITH_VAT"
        result.issues.first { it.code == "AAM_INVOICE_WITH_VAT" }.hu() shouldContain "pedig alanyi adómentes vagy"
    }

    // 2665 kitöltési útmutató (2026), 35. sor, p. 60: the Áfa tv. 135–136. § correction is a payable item with its base.
    @Test
    fun `the owner's capital asset adjustment fills row 35 with its base and tax and adds to the payable total of row 36`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(line("sale", VatTreatment.DOMESTIC_SALE, 100_000, 27_000)),
                capitalAssetAdjustment = CapitalAssetAdjustment(huf(400_400), huf(108_108)),
            )

        result.row("35") shouldBe VatReturnRow("35", huf(400_000), huf(108_000))
        result.row("36") shouldBe VatReturnRow("36", huf(500_000), huf(135_000))
        result.payable shouldBe huf(135_000)
        result.isBlocked shouldBe false
    }

    // 2665 kitöltési útmutató, 75. sor (p. 73): no base for the correction; 76. sor sums rows 63–75.
    @Test
    fun `the owner's extra deduction on an asset fills row 75 without a base and adds to the deductible total of row 76`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(line("sale", VatTreatment.DOMESTIC_SALE, 100_000, 27_000)),
                capitalAssetExtraDeduction = huf(12_000),
            )

        result.row("75") shouldBe VatReturnRow("75", huf(0), huf(12_000))
        result.row("76") shouldBe VatReturnRow("76", huf(0), huf(12_000))
        result.payable shouldBe huf(15_000)
    }

    // 2665 kitöltési útmutató, 77. sor (p. 73): of row 76, the tax on tárgyi eszköz purchases with its base.
    @Test
    fun `a purchase marked as a capital asset is also shown on row 77, which is not added to row 76 again`() {
        val laptop = line("laptop", VatTreatment.DOMESTIC_PURCHASE, 400_000, 108_000).copy(capitalAsset = true)
        val phone = line("phone", VatTreatment.DOMESTIC_PURCHASE, 100_000, 27_000).copy(deductibleShare = BigDecimal("0.5"))

        val result = engine.computePeriod(standard, november, listOf(laptop, phone))

        result.row("77") shouldBe VatReturnRow("77", huf(400_000), huf(108_000))
        result.row("76") shouldBe VatReturnRow("76", huf(500_000), huf(122_000))
    }

    @Test
    fun `without an adjustment row 35 stays off the return`() {
        engine
            .computePeriod(
                standard,
                november,
                listOf(line("sale", VatTreatment.DOMESTIC_SALE, 100_000, 27_000)),
            ).rows.keys shouldNotContain
            "35"
    }

    @Test
    fun `an unsupported VAT case or a missing EU VAT number blocks instead of guessing`() {
        val result =
            engine.computePeriod(
                standard,
                november,
                listOf(line("goods", VatTreatment.UNSUPPORTED, 10_000), line("eu", VatTreatment.EU_B2B_SERVICE_SALE, 10_000)),
            )

        result.issues.map { it.code }.toSet() shouldBe setOf("VAT_UNSUPPORTED", "EU_VAT_NUMBER_MISSING", "A60_MISMATCH")
        result.issues.forEach { it.hu() }
    }

    @Test
    fun `a VAT status change inside the month blocks the period`() {
        val changing =
            profile(
                start = d("2026-06-01"),
                vatStatus =
                    listOf(
                        Period(DateRange(d("2026-06-01"), d("2026-11-14")), VatStatus.SMALL_BUSINESS_EXEMPT),
                        Period(DateRange(d("2026-11-15"), null), VatStatus.STANDARD),
                    ),
            )

        engine.computePeriod(changing, november, emptyList()).issues.map { it.code } shouldContain "VAT_STATUS_CHANGED"
    }
}
