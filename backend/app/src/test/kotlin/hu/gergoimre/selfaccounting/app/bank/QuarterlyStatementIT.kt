package hu.gergoimre.selfaccounting.app.bank

import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.calendar.api.ObligationService
import hu.gergoimre.selfaccounting.app.calendar.api.TrackedObligation
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.Schedule
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import hu.gergoimre.selfaccounting.app.signals.internal.Reminders
import hu.gergoimre.selfaccounting.core.calendar.ObligationKind
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.put
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

/** The BinX account's statement, due once a quarter: its reminder, its calendar task and its signal. */
class QuarterlyStatementIT : BinxIntegrationTest() {
    @Autowired
    lateinit var reminders: Reminders

    @Autowired
    lateinit var obligations: ObligationService

    @Autowired
    lateinit var profiles: ProfileService

    @Autowired
    lateinit var questions: QuestionService

    @Autowired
    lateinit var signalService: SignalService

    /** A full 2026 Q4 export: the quarter's days, no rows needed. */
    private val q4Export = binxExport(emptyList(), start = "2026.10.01", end = "2026.12.31")

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    private fun at(day: String) = clock.fixedAt(ZonedDateTime.parse("${day}T09:00:00+01:00[Europe/Budapest]").toInstant())

    private fun reminderTexts(): List<String> =
        jdbc
            .sql("select text from notification where dedupe_key like 'statement-upload:binx-huf:%' order by dedupe_key")
            .query(String::class.java)
            .list()
            .map { it.orEmpty() }

    private fun quarterTask(start: String): TrackedObligation =
        obligations
            .between(profiles.current()!!.profile, LocalDate.parse("2026-06-01"), LocalDate.parse("2027-12-31"))
            .obligations
            .single { it.obligation.kind == ObligationKind.QUIET_ACCOUNT_CHECK && it.obligation.period.start == LocalDate.parse(start) }

    /** An answer to the question the app asked before this change, kept in the history. */
    private fun oldAnswer(
        quarter: String,
        answer: String,
    ) {
        val question =
            questions.ask(
                QuestionKind.BINX_ACTIVITY,
                Catalog.text("question.BINX_ACTIVITY", "quarter" to quarter),
                listOf(QuestionOption("YES", "option.BINX_ACTIVITY.YES"), QuestionOption("NO", "option.BINX_ACTIVITY.NO")),
                "binx:$quarter",
            )
        questions.answer(checkNotNull(question).id, answer, via = "WEB", actor = "owner")
        settle()
    }

    private fun runMigration(file: String) {
        jdbc.sql(ClassPathResource("db/migration/$file").getContentAsString(Charsets.UTF_8)).update()
    }

    @Test
    fun `the quarterly reminder asks for the BinX export until an import covers the quarter, then stops`() {
        val job = jobRunner.jobs.single { it.name == "quarterly-statement-reminder" }
        job.schedule shouldBe Schedule.Cron("0 0 9 1-5 1,4,7,10 *")
        job.catchUp shouldBe Duration.ofDays(1)
        jobRunner.jobs.map { it.name } shouldNotContain "binx-question"

        at("2027-01-02")
        reminders.quarterlyStatementUpload() shouldBe 1
        reminders.quarterlyStatementUpload() shouldBe 0
        at("2027-01-03")
        reminders.quarterlyStatementUpload() shouldBe 1
        reminderTexts() shouldBe listOf("🏦 Upload the Q4 2026 export of BinX e-pénz", "🏦 Upload the Q4 2026 export of BinX e-pénz")

        upload(q4Export).andExpect { jsonPath("$.status") { value("IMPORTED") } }
        at("2027-01-04")
        reminders.quarterlyStatementUpload() shouldBe 0
        reminderTexts().size shouldBe 2
        count("question", "kind = 'BINX_ACTIVITY'") shouldBe 0
    }

    @Test
    fun `the Was there any movement… question is no longer asked, and an open one is closed`() {
        val open =
            questions.ask(
                QuestionKind.BINX_ACTIVITY,
                Catalog.text("question.BINX_ACTIVITY", "quarter" to "2026 Q3"),
                listOf(QuestionOption("NO", "option.BINX_ACTIVITY.NO")),
                "binx:2026 Q3",
            )
        oldAnswer("2026 Q2", "YES")

        runMigration("V202612301001__inbox_binx_questions_closed.sql")

        jdbc
            .sql(
                "select status from question where id = :id",
            ).param("id", checkNotNull(open).id.value)
            .query(String::class.java)
            .single() shouldBe
            "CANCELLED"
        count("question", "dedupe_key = 'binx:2026 Q2' and status = 'ANSWERED'") shouldBe 1
    }

    @Test
    fun `the retired binx-question job's schedule row is removed, its runs stay in the journal`() {
        jdbc
            .sql(
                "insert into scheduled_job (id, name, state, run_id, claimed_until, last_fire_at, created_at, updated_at) values " +
                    "(gen_random_uuid(), 'binx-question', 'RUNNING', gen_random_uuid(), now() - interval '1 day', now(), now(), now()) " +
                    "on conflict (name) do update set state = 'RUNNING', run_id = gen_random_uuid(), " +
                    "claimed_until = now() - interval '1 day'",
            ).update()
        jdbc
            .sql(
                "insert into job_run (id, job, trigger, attempt, started_at, finished_at, outcome, created_at, updated_at) values " +
                    "(gen_random_uuid(), 'binx-question', 'SCHEDULED', 1, now(), now(), 'SUCCEEDED', now(), now())",
            ).update()

        runMigration("V202612301002__jobs_binx_question_retired.sql")

        count("scheduled_job", "name = 'binx-question'") shouldBe 0
        count("job_run", "job = 'binx-question'") shouldBe 1
    }

    @Test
    fun `the quarterly calendar task is done once an import covers the quarter`() {
        // Today (2026-12-27) an export can vouch only for the days up to yesterday.
        upload(binxExport(emptyList(), start = "2026.10.01", end = "2026.12.26"))
        quarterTask("2026-10-01").done shouldBe false

        at("2027-01-02")
        upload(q4Export, name = "q4.csv")

        quarterTask("2026-10-01").doneReason?.english shouldBe "statement uploaded"
    }

    @Test
    fun `an old YES keeps the quarter's task open without an export, an old NO keeps it done`() {
        oldAnswer("2026 Q3", "YES")
        quarterTask("2026-07-01").done shouldBe false

        truncateAllTables()
        bankAccounts.seed()
        profile()
        oldAnswer("2026 Q3", "NO")
        quarterTask("2026-07-01").doneReason?.english shouldBe "answered: NO"
    }

    @Test
    fun `a missing quarterly export is a signal after the 5th of the month after the quarter, until it is imported`() {
        val missing = "BANK_STATEMENT_MISSING:BinX e-pénz:2026 Q4"

        at("2027-01-05")
        signalService.signals().map { it.dedupeKey } shouldNotContain missing
        at("2027-01-06")
        signalService.signals().map { it.dedupeKey } shouldContain missing
        upload(q4Export)
        signalService.signals().map { it.dedupeKey } shouldNotContain missing
    }
}
