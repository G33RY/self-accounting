package hu.gergoimre.selfaccounting.app.filing.shadow

import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ContributionMonthRead
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ReadReturn
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.ReturnFigures
import hu.gergoimre.selfaccounting.app.filing.internal.shadow.VatRowRead
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class ReturnFiguresTest {
    private val january = LocalDate.parse("2027-01-01") to LocalDate.parse("2027-01-31")
    private val q1 = LocalDate.parse("2027-01-01") to LocalDate.parse("2027-03-31")

    private fun vat(read: ReadReturn) = ReturnFigures.fromReading(FilingKind.VAT_RETURN, read, january.first, january.second)

    private fun ok(vararg rows: VatRowRead) =
        ReadReturn(isTaxReturn = true, formCode = "2765", periodStart = "2027-01-01", periodEnd = "2027-01-31", vatRows = rows.toList())

    @Test
    fun `a '65 reading keeps each printed row as base and tax, with one-digit rows padded`() {
        val reading = vat(ok(VatRowRead("5", "100", "27"), VatRowRead("84", null, "27")))

        reading.applied shouldBe true
        reading.problems.shouldBeEmpty()
        reading.figures shouldBe mapOf("05.base" to BigDecimal(100), "05.tax" to BigDecimal(27), "84.tax" to BigDecimal(27))
    }

    @Test
    fun `another form or period records nothing`() {
        vat(ok().copy(formCode = "2758")).let {
            it.applied shouldBe false
            it.problems.single().key shouldBe "shadow.reading.wrongForm"
        }
        vat(ok().copy(periodStart = "2027-02-01", periodEnd = "2027-02-28")).problems.single().key shouldBe "shadow.reading.wrongPeriod"
        vat(ok().copy(isTaxReturn = false, documentKind = "levél")).applied shouldBe false
    }

    @Test
    fun `a malformed, negative payable or unknown row is left out, the rest is kept`() {
        val reading =
            vat(
                ok(
                    VatRowRead("84", null, "12 000"),
                    VatRowRead("86", null, "-3"),
                    VatRowRead("99", null, "1"),
                    VatRowRead("02", "-10", "-3"),
                ),
            )

        reading.applied shouldBe true
        reading.figures shouldBe mapOf("02.base" to BigDecimal(-10), "02.tax" to BigDecimal(-3))
        reading.problems.map { it.key } shouldBe listOf("shadow.reading.badAmount", "shadow.reading.badAmount", "shadow.reading.unknownRow")
    }

    @Test
    fun `a 2658 total is the sum of its three EV sheets, and only when all three are read`() {
        fun read(vararg months: ContributionMonthRead) =
            ReturnFigures.fromReading(
                FilingKind.CONTRIBUTIONS_2658,
                ReadReturn(
                    isTaxReturn = true,
                    formCode = "2758",
                    periodStart = "2027-01-01",
                    periodEnd = "2027-03-31",
                    contributionMonths = months.toList(),
                ),
                q1.first,
                q1.second,
            )
        val full =
            read(
                ContributionMonthRead("EV-01", "2027-01", "1000", "2000"),
                ContributionMonthRead("EV-02", "2027-02", "1000", "2000"),
                ContributionMonthRead("EV-03", "2027-03", "1100", null),
            )
        full.figures shouldBe mapOf("SZOCHO" to BigDecimal(3100))
        full.problems.single().key shouldBe "shadow.reading.monthsIncomplete"

        // A NAV receipt has no amounts: only its reference is kept.
        read().let {
            it.figures shouldBe emptyMap()
            it.applied shouldBe true
        }
    }
}
