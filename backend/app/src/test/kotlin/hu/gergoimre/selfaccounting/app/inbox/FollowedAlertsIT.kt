package hu.gergoimre.selfaccounting.app.inbox

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.inbox.api.AlertDraft
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.core.Text
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * An alert about a state that changes (the reserve, the items waiting for a category, a shadow
 * return's differences) follows it: reworded in place while the change is no news, replaced and told
 * on news, closed once the state is gone.
 */
class FollowedAlertsIT : IntegrationTest() {
    @Autowired lateinit var alerts: AlertService

    private fun waiting(
        situation: String,
        count: Int,
        severity: Severity = Severity.WARNING,
    ) = AlertDraft(
        "TEST_STATE",
        severity,
        Text(
            "signal.UNCATEGORISED_ITEMS",
            mapOf("count" to "$count"),
            "$count items wait for a category: the returns they belong to wait for them",
        ),
        "$TOPIC$situation",
    )

    /** As the items waiting for a category: fewer is no news. */
    private fun follow(state: AlertDraft?) =
        alerts.follow(TOPIC, state) { open ->
            (state?.text?.params["count"]?.toInt() ?: 0) >= (open.params["count"]?.toInt() ?: 0)
        }

    private fun openCounts(): List<String?> =
        jdbc
            .sql("select message_params->>'count' from alert where code = 'TEST_STATE' and acked_at is null")
            .query(String::class.java)
            .list()

    private fun told() =
        count("notification n", "exists (select 1 from alert a where n.dedupe_key = 'alert:' || a.id and a.code = 'TEST_STATE')")

    @Test
    fun `a change that is no news rewords the open alert in place, and nobody is told again`() {
        follow(waiting("a", 3)).shouldNotBeNull()

        follow(waiting("b", 2)).shouldBeNull()

        openCounts() shouldBe listOf("2")
        count("alert", "code = 'TEST_STATE'") shouldBe 1
        told() shouldBe 1
    }

    @Test
    fun `news replaces the open alert and is told, and a state that is gone closes it`() {
        follow(waiting("a", 2))

        follow(waiting("b", 3)).shouldNotBeNull()

        openCounts() shouldBe listOf("3")
        told() shouldBe 2

        follow(null)

        openCounts() shouldBe emptyList()
    }

    @Test
    fun `a higher severity is news even when the change is not`() {
        follow(waiting("a", 3, Severity.INFO))

        follow(waiting("b", 2, Severity.WARNING)).shouldNotBeNull()

        openCounts() shouldBe listOf("2")
        told() shouldBe 1
    }

    @Test
    fun `a situation the owner acknowledged stays quiet, while one the app closed can alert again`() {
        val first = checkNotNull(follow(waiting("a", 2)))
        alerts.ack(first.id, "owner")

        follow(waiting("a", 2)).shouldBeNull()
        openCounts() shouldBe emptyList()

        follow(waiting("b", 3)).shouldNotBeNull()
        follow(null)
        follow(waiting("b", 3)).shouldNotBeNull()
        openCounts() shouldBe listOf("3")

        // Back to the situation the owner dismissed: the open alert closes rather than repeat it.
        follow(waiting("a", 2)).shouldBeNull()
        openCounts() shouldBe emptyList()
    }

    private companion object {
        const val TOPIC = "test-state:"
    }
}
