package hu.gergoimre.selfaccounting.app.jobs

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.calendar.api.ObligationService
import hu.gergoimre.selfaccounting.app.filing.api.FilingInputs
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.signals.api.SignalService
import hu.gergoimre.selfaccounting.app.signals.internal.YearChangeReminder
import hu.gergoimre.selfaccounting.core.calendar.ObligationKind
import hu.gergoimre.selfaccounting.core.rules.RuleBook
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.put
import java.time.Clock
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

/** The January year-change job: core's checklist as alerts, closed by one question. */
class YearChangeIT : IntegrationTest() {
    @Autowired lateinit var profiles: ProfileService

    @Autowired lateinit var signals: SignalService

    @Autowired lateinit var inputs: FilingInputs

    @Autowired lateinit var alerts: AlertService

    @Autowired lateinit var questions: QuestionService

    @Autowired lateinit var ruleBook: RuleBook

    @Autowired lateinit var obligations: ObligationService

    /** The reminders as they run on 2027-01-05 (the app clock is fixed in December 2026). */
    private val reminders by lazy {
        val january = Clock.fixed(ZonedDateTime.of(2027, 1, 5, 9, 0, 0, 0, BUDAPEST).toInstant(), BUDAPEST)
        YearChangeReminder(profiles, signals, inputs, alerts, questions, ruleBook, january)
    }

    @BeforeEach
    fun profile() {
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()
    }

    @Test
    fun `the checklist items needing action become alerts once, and answering the question closes the obligation`() {
        reminders.yearChange() shouldBeGreaterThan 0
        val raised = count("alert", "dedupe_key like 'year-change:2027:%'")
        raised shouldBeGreaterThan 0
        count("alert", "dedupe_key like 'year-change:2027:%' and severity not in ('WARNING', 'CRITICAL')") shouldBe 0
        // 2027 rule values (minimum wage, work calendar) are still provisional: the checklist says so.
        count("alert", "dedupe_key like 'year-change:2027:%' and message like '%2027%'") shouldBeGreaterThan 0
        // Plain sentences: no rule-book source (notes, links) is quoted to the owner.
        count(
            "alert",
            "dedupe_key like 'year-change:2027:%' and (message like '%http%' or message_key = 'alert.YEAR_CHANGE.withSource')",
        ) shouldBe
            0

        reminders.yearChange() shouldBe 0
        count("alert", "dedupe_key like 'year-change:2027:%'") shouldBe raised
        val question =
            jdbc
                .sql("select id from question where kind = :kind and dedupe_key = 'year-change:2027'")
                .param("kind", QuestionKind.YEAR_CHANGE)
                .query(UUID::class.java)
                .single()

        val checklist = {
            obligations
                .between(profiles.current()!!.profile, LocalDate.parse("2027-01-01"), LocalDate.parse("2027-02-28"))
                .obligations
                .single { it.obligation.kind == ObligationKind.YEAR_CHANGE_CHECKLIST }
        }
        checklist().done shouldBe false
        questions.answer(QuestionId(question), "DONE", via = "WEB", actor = "owner")
        settle()
        checklist().done shouldBe true
    }
}
