package hu.gergoimre.selfaccounting.app.inbox

import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionOption
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.events.QuestionAnswered
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.i18n.OwnerLanguageStore
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.modulith.test.ApplicationModuleTest
import org.springframework.modulith.test.Scenario
import org.springframework.test.context.bean.override.mockito.MockitoBean

@ApplicationModuleTest(ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES)
@MockitoBean(types = [OwnerLanguageStore::class])
class InboxModuleTest : ModuleTest() {
    @Autowired
    lateinit var questions: QuestionService

    @Test
    fun `an answer is announced with the question's kind and the chosen option`(scenario: Scenario) {
        val question =
            checkNotNull(
                questions.ask(
                    QuestionKind.BINX_ACTIVITY,
                    Catalog.text("question.BINX_ACTIVITY", "quarter" to "2026 Q3"),
                    listOf(QuestionOption("NO", "option.BINX_ACTIVITY.NO")),
                ),
            )

        scenario
            .stimulate(Runnable { questions.answer(question.id, "NO", via = "WEB", actor = "owner") })
            .andWaitForEventOfType(QuestionAnswered::class.java)
            .toArriveAndVerify { event ->
                event.questionId shouldBe question.id
                event.kind shouldBe QuestionKind.BINX_ACTIVITY
                event.answer shouldBe "NO"
                event.actor shouldBe "owner"
            }
    }
}
