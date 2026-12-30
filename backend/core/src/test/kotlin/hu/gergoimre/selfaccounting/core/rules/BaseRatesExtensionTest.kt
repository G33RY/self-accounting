package hu.gergoimre.selfaccounting.core.rules

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

/**
 * The rule book's confirmed base-rate history is the floor; rates fetched from MNB extend it past its
 * last known day, and a fetch that leaves a gap or contradicts the floor is rejected. INVENTED rates.
 */
class BaseRatesExtensionTest {
    private val floor =
        BaseRates(
            listOf(
                BaseRateSegment(LocalDate.of(2030, 1, 10), BigDecimal("0.0700")),
                BaseRateSegment(LocalDate.of(2030, 3, 5), BigDecimal("0.0650")),
            ),
            knownUntil = LocalDate.of(2030, 4, 30),
        )

    private fun fetched(
        checkedOn: LocalDate,
        vararg segments: Pair<LocalDate, String>,
    ) = FetchedBaseRates(segments.map { (from, rate) -> BaseRateSegment(from, BigDecimal(rate)) }, checkedOn)

    @Test
    fun `a fetch that agrees with the floor and adds a later change extends the history to the day it was checked`() {
        val merge =
            floor.extendedBy(
                fetched(
                    LocalDate.of(2030, 6, 15),
                    LocalDate.of(2030, 1, 10) to "0.07",
                    LocalDate.of(2030, 3, 5) to "0.065",
                    LocalDate.of(2030, 5, 20) to "0.0600",
                ),
            )

        val rates = merge.shouldBeInstanceOf<BaseRateMerge.Extended>().rates
        rates.knownUntil shouldBe LocalDate.of(2030, 6, 15)
        rates.on(LocalDate.of(2030, 5, 19))?.compareTo(BigDecimal("0.065")) shouldBe 0
        rates.on(LocalDate.of(2030, 6, 15))?.compareTo(BigDecimal("0.06")) shouldBe 0
        rates.on(LocalDate.of(2030, 6, 16)) shouldBe null
    }

    @Test
    fun `a fetch with no change since the floor's last rate keeps that rate up to the day it was checked`() {
        val rates =
            floor
                .extendedBy(fetched(LocalDate.of(2030, 7, 1), LocalDate.of(2030, 3, 5) to "0.0650"))
                .shouldBeInstanceOf<BaseRateMerge.Extended>()
                .rates

        rates.knownUntil shouldBe LocalDate.of(2030, 7, 1)
        rates.on(LocalDate.of(2030, 7, 1))?.compareTo(BigDecimal("0.065")) shouldBe 0
        rates.on(LocalDate.of(2030, 2, 1))?.compareTo(BigDecimal("0.07")) shouldBe 0
    }

    @Test
    fun `a fetch checked before the floor's last known day never shortens the history`() {
        floor
            .extendedBy(fetched(LocalDate.of(2030, 4, 1), LocalDate.of(2030, 3, 5) to "0.0650"))
            .shouldBeInstanceOf<BaseRateMerge.Extended>()
            .rates.knownUntil shouldBe LocalDate.of(2030, 4, 30)
    }

    @Test
    fun `a fetched rate that differs from the confirmed history is rejected, naming the first day they differ`() {
        floor
            .extendedBy(
                fetched(LocalDate.of(2030, 6, 15), LocalDate.of(2030, 1, 10) to "0.0700", LocalDate.of(2030, 3, 5) to "0.0625"),
            ) shouldBe BaseRateMerge.Rejected(BaseRateMerge.Problem.CONTRADICTS_CONFIRMED, LocalDate.of(2030, 3, 5))
    }

    @Test
    fun `a fetched change on another day than the confirmed one is rejected`() {
        floor
            .extendedBy(
                fetched(LocalDate.of(2030, 6, 15), LocalDate.of(2030, 1, 10) to "0.0700", LocalDate.of(2030, 3, 6) to "0.0650"),
            ) shouldBe BaseRateMerge.Rejected(BaseRateMerge.Problem.CONTRADICTS_CONFIRMED, LocalDate.of(2030, 3, 5))
    }

    @Test
    fun `a fetch that does not reach back to the floor's last known day leaves a gap and is rejected`() {
        floor
            .extendedBy(fetched(LocalDate.of(2030, 6, 15), LocalDate.of(2030, 5, 20) to "0.0600")) shouldBe
            BaseRateMerge.Rejected(BaseRateMerge.Problem.GAP, LocalDate.of(2030, 5, 1))
    }

    @Test
    fun `an empty fetch is a gap`() {
        floor.extendedBy(fetched(LocalDate.of(2030, 6, 15))) shouldBe
            BaseRateMerge.Rejected(BaseRateMerge.Problem.GAP, LocalDate.of(2030, 5, 1))
    }
}
