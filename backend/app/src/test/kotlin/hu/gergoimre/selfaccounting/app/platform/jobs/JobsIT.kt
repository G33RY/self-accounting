package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.platform.common.AppException
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The scheduler, runner and journal (docs/spring-platform-adoption.md §5.2, plan §10 step 6 a–f, k).
 * Time moves only through the MutableClock and [tick]; no test waits for a cron. The app's own jobs
 * are parked (their last fire far in the future) so only the test jobs below become due.
 */
@Import(JobsIT.TestJobs::class)
class JobsIT : IntegrationTest() {
    @Autowired
    lateinit var requests: JobRequests

    @Autowired
    lateinit var states: ScheduledJobRepository

    @BeforeEach
    fun resetBodies() {
        cronBody = { DONE }
        manualBody = { DONE }
    }

    private fun local(text: String): Instant = LocalDateTime.parse(text).atZone(BUDAPEST).toInstant()

    private fun at(text: String) = clock.fixedAt(local(text))

    /** Every job has its row; the app's own are parked, the test jobs last fired at [lastFire]. */
    private fun onlyTestJobsDue(lastFire: Instant) {
        dispatcher.expireClaims()
        jdbc
            .sql("update scheduled_job set last_fire_at = :far where name not like 'test-%'")
            .param("far", PARKED.atOffset(ZoneOffset.UTC))
            .update()
        jdbc
            .sql("update scheduled_job set last_fire_at = :at where name like 'test-%'")
            .param("at", lastFire.atOffset(ZoneOffset.UTC))
            .update()
    }

    private fun setLastFire(
        job: String,
        lastFire: Instant,
    ) {
        jdbc
            .sql("update scheduled_job set last_fire_at = :at where name = :job")
            .param("at", lastFire.atOffset(ZoneOffset.UTC))
            .param("job", job)
            .update()
    }

    private fun state(job: String): JobState = states.find(job)!!.state

    // (a) Schedule

    @Test
    fun `a 06-00 job runs exactly once when its time has come, and not a second before`() {
        at("2026-12-28T05:59:59")
        onlyTestJobsDue(local("2026-12-27T06:00:00"))

        tick() shouldBe emptyMap()

        at("2026-12-28T06:00:01")
        tick() shouldBe mapOf(CRON to RunOutcome.SUCCEEDED)
        count("job_run", "job = '$CRON' and trigger = 'SCHEDULED' and scheduled_for = '2026-12-28T06:00:00+01:00'") shouldBe 1
        tick() shouldBe emptyMap()
    }

    @Test
    fun `on both 2027 DST days the 06-00 job fires at 06-00 Budapest time`() {
        // 2027-03-28: clocks go 02:00 → 03:00 (CEST, UTC+2); 2027-10-31: 03:00 → 02:00 (CET, UTC+1).
        for ((day, fireUtc) in listOf("2027-03-28" to "2027-03-28T04:00:00Z", "2027-10-31" to "2027-10-31T05:00:00Z")) {
            at("${day}T05:59:59")
            onlyTestJobsDue(local("${LocalDate.parse(day).minusDays(1)}T06:00:00"))
            tick() shouldBe emptyMap()

            at("${day}T06:00:01")
            tick() shouldBe mapOf(CRON to RunOutcome.SUCCEEDED)
            count("job_run", "job = '$CRON' and scheduled_for = '$fireUtc'") shouldBe 1
        }
    }

    @Test
    fun `every cron job fires at its Budapest times on a normal day and on both DST days`() {
        val cronJobs = jobRunner.jobs.filter { it.schedule is Schedule.Cron && !it.name.startsWith("test-") }
        // Tuesday 2027-01-12 (January: the year-change checklist runs daily), and the DST Sundays.
        val expected =
            mapOf(
                "2027-01-12" to
                    mapOf(
                        "event-publications-prune" to "04:45",
                        "storage-integrity" to "05:30",
                        "nav-sync" to "06:00",
                        "mnb-base-rate" to "06:15",
                        "filings-refresh" to "07:00",
                        "tax-payment-matching" to "07:15",
                        "signals" to "08:00",
                        "year-change-checklist" to "09:00",
                        "mnb-rates" to "12:30",
                    ),
                "2027-03-28" to
                    mapOf(
                        "event-publications-prune" to "04:45",
                        "storage-integrity" to "05:30",
                        "nav-sync" to "06:00",
                        "mnb-base-rate" to "06:15",
                        "filings-refresh" to "07:00",
                        "tax-payment-matching" to "07:15",
                        "signals" to "08:00",
                    ),
                "2027-10-31" to
                    mapOf(
                        "event-publications-prune" to "04:45",
                        "storage-integrity" to "05:30",
                        "nav-sync" to "06:00",
                        "mnb-base-rate" to "06:15",
                        "filings-refresh" to "07:00",
                        "tax-payment-matching" to "07:15",
                        "signals" to "08:00",
                    ),
            )

        for ((day, times) in expected) {
            val date = LocalDate.parse(day)
            val fires =
                cronJobs
                    .associate { job ->
                        val cron = (job.schedule as Schedule.Cron).parsed
                        job.name to
                            generateSequence(cron.next(date.atStartOfDay(BUDAPEST).minusNanos(1))) { cron.next(it) }
                                .takeWhile { it.toLocalDate() == date }
                                .map { it.toLocalTime().toString() }
                                .toList()
                    }.filterValues { it.isNotEmpty() }
            fires - EAFA_STATUS shouldBe times.mapValues { listOf(it.value) }
            fires[EAFA_STATUS] shouldBe everyFiveMinutes(date)
        }
    }

    /** The plan's "cron every 5 minutes", in real time: on DST days the skipped hour has none, the repeated hour twice. */
    private fun everyFiveMinutes(date: LocalDate): List<String> {
        val end = date.plusDays(1).atStartOfDay(BUDAPEST).toInstant()
        return generateSequence(date.atStartOfDay(BUDAPEST).toInstant()) { it.plus(Duration.ofMinutes(5)) }
            .takeWhile { it < end }
            .map { it.atZone(BUDAPEST).toLocalTime().toString() }
            .toList()
    }

    @Test
    fun `the MNB rates job is idle on a Hungarian public holiday`() {
        // 2026-12-25, a Friday: Christmas Day, no MNB fixing.
        at("2026-12-25T12:30:00")

        requests.start("mnb-rates").await() shouldBe RunOutcome.IDLE
    }

    // (b) Missed runs

    @Test
    fun `a fire missed while the app was down is recorded, alerted and caught up once`() {
        at("2026-12-28T09:00:00")
        onlyTestJobsDue(local("2026-12-27T06:00:00"))

        tick() shouldBe mapOf(CRON to RunOutcome.SUCCEEDED)

        count("job_run", "job = '$CRON' and outcome = 'MISSED' and scheduled_for = '2026-12-28T06:00:00+01:00'") shouldBe 1
        count("alert", "code = 'JOB_MISSED'") shouldBe 1
        count("job_run", "job = '$CRON' and trigger = 'CATCH_UP' and outcome = 'SUCCEEDED'") shouldBe 1
        tick() shouldBe emptyMap()
    }

    /** Settings shows one row per job with its latest run: a caught-up miss is behind its catch-up run. */
    @Test
    fun `after a missed fire is caught up, the jobs list shows the catch-up as the job's latest run and no open miss`() {
        at("2026-12-28T09:00:00")
        onlyTestJobsDue(local("2026-12-27T06:00:00"))

        tick() shouldBe mapOf(CRON to RunOutcome.SUCCEEDED)

        mockMvc.get("/api/v1/jobs").andExpect {
            jsonPath("$[?(@.name == '$CRON')].lastOutcome") { value("SUCCEEDED") }
            jsonPath("$[?(@.name == '$CRON')].missedRunAt") { value(null as Any?) }
        }
    }

    /** Settings' table: one row per job, its latest run; the miss a catch-up covered is not a row of its own. */
    @Test
    fun `the latest runs list each job once, with its latest run, newest first`() {
        at("2026-12-28T09:00:00")
        onlyTestJobsDue(local("2026-12-27T06:00:00"))
        tick() shouldBe mapOf(CRON to RunOutcome.SUCCEEDED)
        count("job_run", "job = '$CRON'") shouldBe 2

        val body =
            mockMvc
                .get("/api/v1/job-runs") { param("latest", "true") }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.nextCursor") { value(null as Any?) }
                }.andReturn()
                .response.contentAsString
        val items = json.mapper.readTree(body)["items"]
        val cron = (0 until items.size()).map { items[it] }.filter { it["job"].asString() == CRON }
        cron.map { it["outcome"].asString() to it["trigger"].asString() } shouldBe listOf("SUCCEEDED" to "CATCH_UP")
        val names = (0 until items.size()).map { items[it]["job"].asString() }
        names shouldBe names.distinct()
    }

    @Test
    fun `a reconciliation missed six days ago is recorded and alerted but not run, and the jobs list shows it`() {
        at("2027-01-11T07:30:00")
        onlyTestJobsDue(local("2027-01-11T07:30:00"))
        setLastFire("monthly-reconciliation", local("2026-12-05T07:30:00"))

        tick() shouldBe emptyMap()

        count("job_run", "job = 'monthly-reconciliation' and outcome = 'MISSED' and scheduled_for = '2027-01-05T07:30:00+01:00'") shouldBe 1
        count("job_run", "job = 'monthly-reconciliation' and outcome <> 'MISSED'") shouldBe 0
        count("alert", "code = 'JOB_MISSED'") shouldBe 1
        mockMvc.get("/api/v1/jobs").andExpect {
            jsonPath("$[?(@.name == 'monthly-reconciliation')].missedRunAt") { value("2027-01-05T06:30:00Z") }
        }
        tick() shouldBe emptyMap()
    }

    @Test
    fun `a job seen for the first time does not run for fires before it was known`() {
        at("2026-12-28T06:00:01")

        tick() shouldBe emptyMap()

        count("job_run") shouldBe 0
        states.find(CRON)!!.lastFireAt shouldBe local("2026-12-28T06:00:01")
    }

    // (c) Retry, (k) the jobs endpoint

    @Test
    fun `a failing job retries at the policy's times, gives up with one alert, and its next fire starts afresh`() {
        cronBody = { error("NAV is down") }
        at("2026-12-28T06:00:01")
        onlyTestJobsDue(local("2026-12-27T06:00:00"))

        tick() shouldBe mapOf(CRON to RunOutcome.FAILED)
        count("job_run", "job = '$CRON' and outcome = 'FAILED' and attempt = 1 and next_attempt_at = '2026-12-28T06:05:01+01:00'") shouldBe
            1
        mockMvc.get("/api/v1/jobs").andExpect {
            jsonPath("$[?(@.name == '$CRON')].state") { value("RETRY_PENDING") }
            jsonPath("$[?(@.name == '$CRON')].nextAttemptAt") { value("2026-12-28T05:05:01Z") }
        }

        clock.advance(Duration.ofMinutes(5).minusSeconds(1))
        tick() shouldBe emptyMap()
        clock.advance(Duration.ofSeconds(1))
        tick() shouldBe mapOf(CRON to RunOutcome.FAILED)
        count("job_run", "job = '$CRON' and trigger = 'RETRY' and attempt = 2") shouldBe 1

        clock.advance(Duration.ofMinutes(10))
        tick() shouldBe mapOf(CRON to RunOutcome.FAILED)
        count("job_run", "job = '$CRON' and attempt = 3 and next_attempt_at is null") shouldBe 1
        state(CRON) shouldBe JobState.GAVE_UP
        count("alert", "code = 'JOB_FAILED'") shouldBe 1
        mockMvc.get("/api/v1/jobs").andExpect { jsonPath("$[?(@.name == '$CRON')].state") { value("GAVE_UP") } }
        clock.advance(Duration.ofHours(1))
        tick() shouldBe emptyMap()

        cronBody = { DONE }
        at("2026-12-29T06:00:01")
        tick() shouldBe mapOf(CRON to RunOutcome.SUCCEEDED)
        count("job_run", "job = '$CRON' and trigger = 'SCHEDULED' and attempt = 1 and outcome = 'SUCCEEDED'") shouldBe 1
        state(CRON) shouldBe JobState.IDLE
    }

    @Test
    fun `the owner restarts a job that gave up from the jobs endpoint`() {
        cronBody = { error("NAV is down") }
        at("2026-12-28T10:00:00")
        onlyTestJobsDue(local("2026-12-28T06:00:00"))
        requests.start(CRON).await() shouldBe RunOutcome.FAILED
        clock.advance(Duration.ofMinutes(5))
        tick() shouldBe mapOf(CRON to RunOutcome.FAILED)
        clock.advance(Duration.ofMinutes(10))
        tick() shouldBe mapOf(CRON to RunOutcome.FAILED)
        state(CRON) shouldBe JobState.GAVE_UP

        cronBody = { DONE }
        awaitRun(mockMvc.post("/api/v1/jobs/$CRON/run") { idempotencyKey() }.andExpect { status { isAccepted() } }) shouldBe
            RunOutcome.SUCCEEDED

        state(CRON) shouldBe JobState.IDLE
        count("job_run", "job = '$CRON' and trigger = 'MANUAL' and outcome = 'SUCCEEDED'") shouldBe 1
    }

    @Test
    fun `a run whose failure is final is failed, not retried and not alerted, and the job stays ready`() {
        manualBody = { throw JobRunFailed(Catalog.text("job.result.alertsRaised", "count" to 0), retry = false) }

        requests.start(MANUAL).await() shouldBe RunOutcome.FAILED

        count("job_run", "job = '$MANUAL' and outcome = 'FAILED' and next_attempt_at is null") shouldBe 1
        state(MANUAL) shouldBe JobState.IDLE
        count("alert", "code = 'JOB_FAILED'") shouldBe 0
        clock.advance(Duration.ofHours(2))
        tick()[MANUAL] shouldBe null
        mockMvc.get("/api/v1/operations/health").andExpect { jsonPath("$.jobs.gaveUp") { isEmpty() } }
    }

    // (d) Timeout

    @Test
    fun `a body that outlives its timeout is timed out and sees the interrupt`() {
        val interrupted = AtomicBoolean(false)
        slowBody = {
            try {
                CountDownLatch(1).await()
            } catch (_: InterruptedException) {
                interrupted.set(true)
            }
            DONE
        }

        requests.start(SLOW).await() shouldBe RunOutcome.TIMED_OUT

        interrupted.get() shouldBe true
        count("job_run", "job = '$SLOW' and outcome = 'TIMED_OUT' and next_attempt_at is not null") shouldBe 1
        state(SLOW) shouldBe JobState.RETRY_PENDING
    }

    @Test
    fun `a body that ignores the interrupt keeps its claim, so nothing overlaps it, and is reported stuck`() {
        val interrupted = CountDownLatch(1)
        val release = CountDownLatch(1)
        slowBody = {
            while (release.count > 0) {
                try {
                    release.await()
                } catch (_: InterruptedException) {
                    interrupted.countDown()
                }
            }
            DONE
        }

        val run = requests.start(SLOW)
        interrupted.await(10, TimeUnit.SECONDS) shouldBe true

        state(SLOW) shouldBe JobState.RUNNING
        shouldThrow<AppException> { requests.start(SLOW) }.errorType shouldBe JobError.ALREADY_RUNNING
        // The claim lasts twice the 300 ms timeout.
        clock.advance(Duration.ofSeconds(1))
        dispatcher.expireClaims()
        count("alert", "code = 'JOB_STUCK'") shouldBe 1
        state(SLOW) shouldBe JobState.RUNNING

        release.countDown()
        run.await() shouldBe RunOutcome.TIMED_OUT
        state(SLOW) shouldBe JobState.RETRY_PENDING
    }

    // (e) Overlap

    @Test
    fun `two starts at once give one run, and a start during it answers 409`() {
        val release = CountDownLatch(1)
        manualBody = {
            release.await()
            DONE
        }

        val starts =
            (1..2)
                .map { CompletableFuture.supplyAsync { runCatching { requests.start(MANUAL) } } }
                .map { it.join() }
        val started = starts.mapNotNull { it.getOrNull() }
        started.size shouldBe 1
        starts
            .mapNotNull { it.exceptionOrNull() }
            .single()
            .shouldBeInstanceOf<AppException>()
            .errorType shouldBe JobError.ALREADY_RUNNING

        val conflict = mockMvc.post("/api/v1/jobs/$MANUAL/run") { idempotencyKey() }.andExpect { status { isConflict() } }
        conflict.andReturn().response.contentAsString shouldContain "The job \u201C$MANUAL\u201D is already running."

        release.countDown()
        started.single().await() shouldBe RunOutcome.SUCCEEDED
        count("job_run", "job = '$MANUAL'") shouldBe 1
    }

    // (f) Crash

    @Test
    fun `a run that died with the process is abandoned at the next start and counts as an attempt`() {
        at("2026-12-28T06:00:01")
        onlyTestJobsDue(local("2026-12-28T06:00:00"))
        val runId = UUID.randomUUID()
        val startedAt = local("2026-12-28T05:59:00").atOffset(ZoneOffset.UTC)
        jdbc
            .sql(
                "insert into job_run (id, job, trigger, attempt, started_at, outcome, created_at, updated_at) " +
                    "values (:id, :job, 'SCHEDULED', 1, :at, 'RUNNING', :at, :at)",
            ).param("id", runId)
            .param("job", CRON)
            .param("at", startedAt)
            .update()
        jdbc
            .sql("update scheduled_job set state = 'RUNNING', run_id = :id, claimed_until = :until where name = :job")
            .param("id", runId)
            .param("until", startedAt.plusSeconds(10))
            .param("job", CRON)
            .update()

        // What StartupJobs does first when the app starts.
        dispatcher.expireClaims()

        count("job_run", "id = '$runId' and outcome = 'ABANDONED' and next_attempt_at = '2026-12-28T06:05:01+01:00'") shouldBe 1
        states.find(CRON)!!.let {
            it.state shouldBe JobState.RETRY_PENDING
            it.attempts shouldBe 1
        }
        clock.advance(Duration.ofMinutes(5))
        tick() shouldBe mapOf(CRON to RunOutcome.SUCCEEDED)
        count("job_run", "job = '$CRON' and trigger = 'RETRY' and attempt = 2") shouldBe 1
    }

    @TestConfiguration
    class TestJobs {
        @Bean
        fun testCronJob() = Job(CRON, Schedule.Cron("0 0 6 * * *"), Duration.ofSeconds(30), POLICY) { cronBody(it) }

        @Bean
        fun testSlowJob() = Job(SLOW, Schedule.OnRequest, Duration.ofMillis(300), POLICY) { slowBody(it) }

        @Bean
        fun testManualJob() = Job(MANUAL, Schedule.OnRequest, Duration.ofSeconds(30), POLICY) { manualBody(it) }
    }

    companion object {
        const val CRON = "test-cron"
        const val SLOW = "test-slow"
        const val MANUAL = "test-manual"
        private const val EAFA_STATUS = "eafa-status"
        private val POLICY = RetryPolicy(3, Duration.ofMinutes(5), Duration.ofHours(1))
        private val PARKED: Instant = Instant.parse("2100-01-01T00:00:00Z")

        /** What these jobs report does not matter here; any catalog text will do. */
        private val DONE = JobOutcome.Done(Catalog.text("job.result.alertsRaised", "count" to 0))

        @Volatile
        var cronBody: (JobContext) -> JobOutcome = { DONE }

        @Volatile
        var slowBody: (JobContext) -> JobOutcome = { DONE }

        @Volatile
        var manualBody: (JobContext) -> JobOutcome = { DONE }
    }
}
