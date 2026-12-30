package hu.gergoimre.selfaccounting.app.jobs

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldNotMatch
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.util.UUID

/** Settings › Scheduled jobs: what a run did, as a sentence the owner reads in their language. */
class JobRunResultIT : IntegrationTest() {
    private fun runs(language: String): String =
        mockMvc
            .get("/api/v1/job-runs") { header(HttpHeaders.ACCEPT_LANGUAGE, language) }
            .andReturn()
            .response
            .contentAsString

    private fun refreshResult(language: String): Map<*, *> {
        val items = json.read(runs(language), Map::class.java)["items"] as List<*>
        val run = items.map { it as Map<*, *> }.first { it["job"] == "filings-refresh" }
        return run["summary"] as Map<*, *>
    }

    @Test
    fun `a finished run tells what it did in the owner's language, with counts and no ids`() {
        // Saving the first profile builds every return since the start, through a filings-refresh run.
        mockMvc
            .put("/api/v1/profile") {
                contentType = MediaType.APPLICATION_JSON
                content = TestProfiles.json()
            }.andExpect { status { isOk() } }
        settle()

        val english = refreshResult("en")
        english["key"] shouldBe "job.result.filingsRefresh"
        val message = english["message"] as String
        message shouldBe "Returns computed: ${(english["params"] as Map<*, *>)["computed"]}, new versions: " +
            "${(english["params"] as Map<*, *>)["created"]}, self-revisions: 0."
        message shouldNotMatch Regex(".*[0-9a-f]{8}-[0-9a-f]{4}-.*")
        message shouldNotContain "RefreshSummary"

        (refreshResult("hu")["message"] as String).startsWith("Kiszámolt bevallások:") shouldBe true
    }

    @Test
    fun `a run recorded by an older version as program output shows a plain sentence instead`() {
        val filingId = UUID.randomUUID()
        jdbc
            .sql(
                "insert into job_run (id, job, trigger, attempt, started_at, finished_at, outcome, summary, created_at, updated_at) " +
                    "values (:id, 'filings-refresh', 'SCHEDULED', 1, now(), now(), 'SUCCEEDED', :summary, now(), now())",
            ).param("id", UUID.randomUUID())
            .param(
                "summary",
                "RefreshSummary(computed=4, created=1, selfRevisions=0, note=null, changes=[FilingChange(filingId=$filingId, " +
                    "kind=VAT_RETURN, periodStart=2026-11-01, periodEnd=2026-11-30, version=2, selfRevision=false, alertId=null)])",
            ).update()

        val english = refreshResult("en")
        english["key"] shouldBe "job.result.unrecorded"
        english["message"] shouldBe "Finished. This run was recorded by an older version, without a summary."
        (refreshResult("hu")["message"] as String) shouldNotContain filingId.toString()
    }
}
