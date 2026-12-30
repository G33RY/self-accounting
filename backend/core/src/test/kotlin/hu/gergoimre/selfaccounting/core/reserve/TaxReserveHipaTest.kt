package hu.gergoimre.selfaccounting.core.reserve

import hu.gergoimre.selfaccounting.core.Fixtures.d
import hu.gergoimre.selfaccounting.core.Fixtures.profile
import hu.gergoimre.selfaccounting.core.atalany.RevenueItem
import hu.gergoimre.selfaccounting.core.hu
import hu.gergoimre.selfaccounting.core.money.bd
import hu.gergoimre.selfaccounting.core.money.huf
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

/**
 * The HIPA part of the reserve: the banded base (Htv. 39/A. §) is a fixed amount per band, so a
 * small revenue still sets aside the band's tax, by days. The owner is told how it is worked out.
 */
class TaxReserveHipaTest {
    private val reserves = TaxReserves(RuleBook.DEFAULT)

    @Test
    fun `a business that started this year sets aside the banded HIPA by days however small its revenue, and says how`() {
        // Invented: started 1 July, 5 000 Ft revenue by 28 September (90 of its 184 liable days).
        val owner = profile(start = d("2026-07-01"))
        val revenue = listOf(RevenueItem(d("2026-08-10"), huf(5_000), bd("0.45"), "r1"))

        val reserve = reserves.on(owner, d("2026-09-28"), revenue, unpaidReturns = huf(0), vatSoFar = huf(0), hipaAdvancePaid = huf(0))

        // 39/A. § (2) a), (3): 2 500 000 × 184/365 = 1 260 274 base, 2% = 25 205 for the year; 90/184 of it so far.
        reserve.localBusinessTax shouldBe huf(12_329)
        val basis = reserve.localBusinessTaxBasis.shouldNotBeNull()
        basis.english shouldContain "HUF\u00A02,500,000"
        basis.english shouldContain "Budapest 2%"
        basis.english shouldContain "184 of 365 days"
        basis.english shouldContain "HUF\u00A025,205 for the year"
        basis.english shouldContain "HUF\u00A012,329"
        basis.english shouldContain "general method (Local Tax Act § 39)"
        basis.hu() shouldContain "2\u00A0500\u00A0000\u00A0Ft"
    }

    @Test
    fun `after the first year the basis names the advance paid and leaves out the first-year method choice`() {
        val owner = profile(start = d("2025-01-01"))
        val revenue = listOf(RevenueItem(d("2026-02-10"), huf(400_000), bd("0.45"), "r1"))

        val reserve =
            reserves.on(owner, d("2026-06-30"), revenue, unpaidReturns = huf(0), vatSoFar = huf(0), hipaAdvancePaid = huf(20_000))

        val basis = reserve.localBusinessTaxBasis.shouldNotBeNull()
        basis.english shouldContain "less the HUF\u00A020,000 advance paid"
        (basis.english.contains("first year")) shouldBe false
        basis.hu()
    }
}
