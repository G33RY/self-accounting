package hu.gergoimre.selfaccounting.app.fx

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.fx.api.BaseRateService
import hu.gergoimre.selfaccounting.app.fx.internal.MnbClient
import hu.gergoimre.selfaccounting.app.fx.internal.MnbException
import hu.gergoimre.selfaccounting.app.platform.jobs.JobRequests
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.core.money.Forint
import hu.gergoimre.selfaccounting.core.revision.SelfCheckSurcharge
import hu.gergoimre.selfaccounting.core.rules.BaseRateSegment
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.get
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The MNB base rate fetched daily: it extends the rule book's confirmed history past 2026-12-30, and a
 * fetch that fails, leaves a gap or contradicts the confirmed history changes nothing and alerts the owner.
 * The 2027 rate change is INVENTED.
 */
class MnbBaseRateIT : IntegrationTest() {
    @Autowired lateinit var baseRates: BaseRateService

    @Autowired lateinit var requests: JobRequests

    private fun <T> anyArg(): T = ArgumentMatchers.any<T>()

    /** MNB's answer for 2024-09 to 2026-12 (the rule book's confirmed history), as the service gives it. */
    private val confirmed =
        MnbClient.parseBaseRates(javaClass.getResource("/mnb/get-central-bank-base-rate-2024-09-01_2026-12-30.xml")!!.readText())

    private val cut2027 = BaseRateSegment(LocalDate.of(2027, 1, 27), BigDecimal("0.0525"))

    private fun on(day: String) =
        clock.fixedAt(ZonedDateTime.of(LocalDate.parse(day).atTime(10, 0), ZoneId.of("Europe/Budapest")).toInstant())

    private fun fetchNow(): RunOutcome = requests.start("mnb-base-rate").await()

    /** 10,000,000 Ft more VAT due 2027-01-20, self-checked 2027-02-10: 21 days from the day after the due date. */
    private fun surcharge() =
        SelfCheckSurcharge.compute(
            checkNotNull(baseRates.selfCheckSurcharge()),
            SelfCheckSurcharge.Input(
                Forint.of(10_000_000),
                LocalDate.of(2027, 1, 20),
                LocalDate.of(2027, 2, 10),
                repeated = false,
                refundClaim = false,
                originalSubmittedInEafa = null,
            ),
        )

    @Test
    fun `a fetched 2027 rate change is used by the self-check surcharge after the rule book's last known day`() {
        on("2027-02-10")
        surcharge().shouldBeInstanceOf<SelfCheckSurcharge.Result.RateUnknown>()
        `when`(mnb.getBaseRates(anyArg(), anyArg())).thenReturn(confirmed + cut2027)

        fetchNow() shouldBe RunOutcome.SUCCEEDED

        // Asked from the day before the first confirmed rate took effect, through today.
        verify(mnb).getBaseRates(LocalDate.of(2024, 9, 24), LocalDate.of(2027, 2, 10))
        // 6 days at 5.50% (0.015% a day) and 15 days at 5.25% (0.014% a day, Art. 209. § (2) cut):
        // 10,000,000 × (6 × 0.00015 + 15 × 0.00014) = 30,000 Ft; at 5.50% throughout it would be 31,500.
        surcharge().shouldBeInstanceOf<SelfCheckSurcharge.Result.Due>().amount shouldBe Forint.of(30_000)
        count("base_rate") shouldBe 6
    }

    @Test
    fun `the owner sees the current base rate, since when it is in force and when it was last checked`() {
        on("2027-02-10")
        `when`(mnb.getBaseRates(anyArg(), anyArg())).thenReturn(confirmed + cut2027)
        fetchNow()

        mockMvc.get("/api/v1/operations/health").andExpect {
            status { isOk() }
            jsonPath("$.baseRate.rate") { value(0.0525) }
            jsonPath("$.baseRate.since") { value("2027-01-27") }
            jsonPath("$.baseRate.checkedAt") { value("2027-02-10T09:00:00Z") }
        }
    }

    @Test
    fun `before any fetch the owner sees the rule book's rate, never checked`() {
        mockMvc.get("/api/v1/operations/health").andExpect {
            status { isOk() }
            jsonPath("$.baseRate.rate") { value(0.055) }
            jsonPath("$.baseRate.since") { value("2026-08-26") }
            jsonPath("$.baseRate.checkedAt") { doesNotExist() }
        }
    }

    @Test
    fun `a fetch that contradicts the confirmed history keeps the last good history and alerts the owner`() {
        on("2027-01-05")
        `when`(mnb.getBaseRates(anyArg(), anyArg())).thenReturn(confirmed)
        fetchNow() shouldBe RunOutcome.SUCCEEDED

        on("2027-02-10")
        val wrong = confirmed.map { if (it.from == LocalDate.of(2026, 8, 26)) it.copy(rate = BigDecimal("0.0500")) else it }
        `when`(mnb.getBaseRates(anyArg(), anyArg())).thenReturn(wrong + cut2027)

        fetchNow() shouldBe RunOutcome.FAILED

        checkNotNull(baseRates.selfCheckSurcharge()).baseRates.value.knownUntil shouldBe LocalDate.of(2027, 1, 5)
        surcharge().shouldBeInstanceOf<SelfCheckSurcharge.Result.RateUnknown>()
        val alert =
            jdbc
                .sql("select message from alert where code = 'MNB_BASE_RATE_REJECTED'")
                .query(String::class.java)
                .single()
        alert shouldBe
            "MNB's base-rate service gives another rate for 2026-08-26 than the rule book's confirmed history, " +
            "so the fetched rates were not used. Self-checks after 2027-01-05 wait until the base rate is confirmed."
    }

    @Test
    fun `a fetch that does not reach the confirmed history leaves a gap and is not used`() {
        on("2027-02-10")
        `when`(mnb.getBaseRates(anyArg(), anyArg())).thenReturn(listOf(cut2027))

        fetchNow() shouldBe RunOutcome.FAILED

        checkNotNull(baseRates.selfCheckSurcharge()).baseRates.value.knownUntil shouldBe LocalDate.of(2026, 12, 30)
        count("base_rate") shouldBe 0
        jdbc
            .sql("select message from alert where code = 'MNB_BASE_RATE_REJECTED'")
            .query(String::class.java)
            .single() shouldBe
            "MNB's base-rate service does not say which rate was in force on 2026-12-31, " +
            "so the fetched rates were not used. Self-checks after 2026-12-30 wait until the base rate is confirmed."
    }

    @Test
    fun `when MNB cannot be reached the history stays as it was and the run fails to be retried`() {
        on("2027-02-10")
        `when`(mnb.getBaseRates(anyArg(), anyArg())).thenThrow(MnbException("MNB request failed: timeout"))

        fetchNow() shouldBe RunOutcome.FAILED

        baseRates
            .selfCheckSurcharge()
            .shouldNotBeNull()
            .baseRates.value.knownUntil shouldBe LocalDate.of(2026, 12, 30)
        count("base_rate") shouldBe 0
    }
}
