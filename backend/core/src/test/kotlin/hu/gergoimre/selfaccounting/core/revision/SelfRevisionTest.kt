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
}
