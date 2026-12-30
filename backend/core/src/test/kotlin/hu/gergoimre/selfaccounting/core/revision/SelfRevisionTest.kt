package hu.gergoimre.selfaccounting.core.revision

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.atalany.AtalanyEngine
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import hu.gergoimre.selfaccounting.core.time.DateRange
import hu.gergoimre.selfaccounting.core.time.Quarter
import hu.gergoimre.selfaccounting.core.vat.VatEngine
import hu.gergoimre.selfaccounting.core.vat.VatLine
import hu.gergoimre.selfaccounting.core.vat.VatTreatment
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class SelfRevisionTest {
    private val october = DateRange(d("2026-10-01"), d("2026-10-31"))
    private val standard = profile(start = d("2026-06-01"))

    private fun line(
        id: String,
        treatment: VatTreatment,
        net: Long,
        vat: Long,
    ) = VatLine(id, d("2026-10-10"), treatment, huf(net), bd("0.27"), huf(vat))

    private fun vat(vararg lines: VatLine) = VatEngine(RuleBook.DEFAULT).computePeriod(standard, october, lines.toList())

    private val sale = line("sale", VatTreatment.DOMESTIC_SALE, 120_000, 32_400)

    @Test
    fun `an identical recomputation needs no self-revision`() {
        val revision = SelfRevision.diffVat(vat(sale), vat(sale))

        revision.needsSelfRevision shouldBe false
        revision.issues.shouldBeEmpty()
    }

    @Test
    fun `a sale missing from the filed return gives the changed rows, the extra payable and a blocking issue`() {
        val missed = line("late", VatTreatment.DOMESTIC_SALE, 100_000, 27_000)

        val revision = SelfRevision.diffVat(vat(sale), vat(sale, missed))

        revision.rowChanges.map { it.code } shouldBe listOf("07", "36", "83", "84")
        revision.deltaPayable shouldBe huf(27_000)
        revision.issues.single().code shouldBe "SELF_REVISION_NEEDED"
        revision.issues.single().blocking shouldBe true
        revision.issues.single().hu() shouldContain "önellenőrzés kell"
    }

    @Test
    fun `a forgotten purchase invoice points to deferring the deduction instead of self-revising`() {
        val purchase = line("p", VatTreatment.DOMESTIC_PURCHASE, 20_000, 5_400)

        val revision = SelfRevision.diffVat(vat(sale), vat(sale, purchase))

        revision.deltaPayable shouldBe huf(-5_000)
        revision.issues.map { it.code } shouldBe listOf("SELF_REVISION_NEEDED", "DEDUCTION_MAY_BE_DEFERRED")
    }

    @Test
    fun `a missed átalány revenue changes the quarter's taxes and needs self-revision`() {
        val engine = AtalanyEngine(RuleBook.DEFAULT)
        val profile = profile()
        val base = listOf(RevenueItem(d("2026-02-10"), huf(4_000_000), bd("0.45"), "a"))
        val missed = base + RevenueItem(d("2026-03-10"), huf(2_000_000), bd("0.45"), "b")
        val filed = engine.computeYear(profile, 2026, base).quarters.first { it.quarter == Quarter(2026, 1) }
        val recomputed = engine.computeYear(profile, 2026, missed).quarters.first { it.quarter == Quarter(2026, 1) }

        val revision = SelfRevision.diffQuarter(filed, recomputed)

        revision.needsSelfRevision shouldBe true
        revision.changes.first().name shouldBe "revenueCumulative"
        revision.issues.first().code shouldBe "SELF_REVISION_NEEDED"
        revision.deltaPersonalIncomeTax.signum shouldBe 1
    }

    // Due 2026-07-20, self-revised 2026-08-19: 30 days at 6.50 % ÷ 365 = 0.017808 → 0.017 % a day.
    private val rates = listOf(BaseRatePeriod(d("2024-09-25"), bd("6.50")))

    @Test
    fun `the surcharge is the base rate over 365, cut to three decimals, for every day of delay`() {
        val surcharge =
            SelfRevision.surcharge(
                huf(100_000),
                d("2026-07-20"),
                d("2026-08-19"),
                rates,
                repeated = false,
                situation = PaymentSituation.UNPAID,
            )

        surcharge.days shouldBe 30
        surcharge.amount shouldBe huf(510)
    }

    @Test
    fun `a repeated self-revision of the same return pays one and a half times`() {
        SelfRevision
            .surcharge(
                huf(100_000),
                d("2026-07-20"),
                d("2026-08-19"),
                rates,
                repeated = true,
                situation = PaymentSituation.UNPAID,
            ).amount shouldBe
            huf(765)
    }

    @Test
    fun `a base-rate change during the delay applies from its day`() {
        val changed = rates + BaseRatePeriod(d("2026-08-05"), bd("13.00"))

        // 15 days at 0.017 % and 15 days at 13.00 ÷ 365 = 0.035616 → 0.035 %: 255 + 525.
        SelfRevision
            .surcharge(
                huf(100_000),
                d("2026-07-20"),
                d("2026-08-19"),
                changed,
                repeated = false,
                situation = PaymentSituation.UNPAID,
            ).amount shouldBe
            huf(780)
    }

    @Test
    fun `tax already paid in full caps the surcharge at 5000 forints`() {
        val surcharge =
            SelfRevision.surcharge(
                huf(10_000_000),
                d("2026-07-20"),
                d("2026-08-19"),
                rates,
                repeated = false,
                situation = PaymentSituation.PAID_IN_FULL,
            )

        surcharge.amount shouldBe huf(5_000)
    }

    @Test
    fun `a correction in the taxpayer's favour carries no surcharge`() {
        SelfRevision
            .surcharge(
                huf(-50_000),
                d("2026-07-20"),
                d("2026-08-19"),
                rates,
                repeated = false,
                situation = PaymentSituation.UNPAID,
            ).amount shouldBe
            huf(0)
    }

    @Test
    fun `missing base rates or a later-return cap block instead of guessing`() {
        SelfRevision
            .surcharge(
                huf(100_000),
                d("2026-07-20"),
                d("2026-08-19"),
                emptyList(),
                false,
                PaymentSituation.UNPAID,
            ).issues
            .single()
            .let {
                it.code shouldBe "BASE_RATE_MISSING"
                it.hu() shouldContain "jegybanki alapkamat"
            }
        SelfRevision
            .surcharge(
                huf(100_000),
                d("2026-07-20"),
                d("2026-08-19"),
                rates,
                false,
                PaymentSituation.DECLARED_IN_LATER_RETURN,
            ).amount shouldBe
            null
    }
}
