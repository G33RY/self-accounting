package hu.gergoimre.selfaccounting.app.filing

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

/** "Test the eÁFA connection" on a server without the eÁFA settings says what to set, instead of failing. */
class EafaConnectionNotSetUpIT : IntegrationTest() {
    @Test
    fun `without the eÁFA settings the test says what to set up`() {
        val started = mockMvc.post("/api/v1/jobs/eafa-connection-test/run") { idempotencyKey() }

        awaitRun(started) shouldBe RunOutcome.FAILED
        val runId = Regex("\"runId\"\\s*:\\s*\"([^\"]+)\"").find(started.andReturn().response.contentAsString)!!.groupValues[1]
        val body =
            mockMvc
                .get("/api/v1/job-runs/$runId")
                .andReturn()
                .response
                .getContentAsString(Charsets.UTF_8)
        body shouldContain "not set up on the server"
    }
}
