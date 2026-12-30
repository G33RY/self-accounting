package hu.gergoimre.selfaccounting.app.profile

import com.jayway.jsonpath.JsonPath
import hu.gergoimre.platform.web.etag.ETagSupport
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.concurrently
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.ifMatch
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.awaitility.Awaitility
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

class ProfileIT : IntegrationTest() {
    @Autowired
    lateinit var filings: FilingService

    @Autowired
    lateinit var dataSource: DataSource

    /** A save based on the latest version, as the profile page sends it. */
    private fun put(body: String) = put(body, mockMvc.profileETag()).also { settle() }

    private fun put(
        body: String,
        etag: String?,
    ) = mockMvc.put("/api/v1/profile") {
        etag?.let { ifMatch(it) }
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    private fun versions() =
        jdbc
            .sql("select version from profile_version order by version")
            .query(Int::class.java)
            .list()

    /** Two saves started together; their statuses, sorted. */
    private fun concurrently(
        body: String,
        etag: String?,
    ): List<Int> {
        val save = { put(body, etag).andReturn().response }
        return concurrently(save, save).map { it.status }
    }

    @Test
    fun `there is no profile until one is saved, and each save is a new version`() {
        // No error, so the browser logs none when Settings loads before the first save.
        mockMvc.get("/api/v1/profile").andExpect {
            status { isNoContent() }
            content { string("") }
        }

        put(TestProfiles.json()).andExpect { jsonPath("$.version") { value(1) } }
        put(TestProfiles.json(reason = "Ugyanaz")).andExpect { jsonPath("$.version") { value(2) } }

        mockMvc.get("/api/v1/profile").andExpect {
            jsonPath("$.version") { value(2) }
            jsonPath("$.profile.activities[0].value[0].costRatio") { value(0.45) }
        }
    }

    @Test
    fun `the profile answers its version as the ETag, and a save with it answers the next one`() {
        put(TestProfiles.json())
        mockMvc.get("/api/v1/profile").andExpect { header { string("ETag", ETagSupport.toETag(1)) } }

        put(TestProfiles.json(reason = "Második"), ETagSupport.toETag(1)).andExpect {
            status { isOk() }
            header { string("ETag", ETagSupport.toETag(2)) }
            jsonPath("$.version") { value(2) }
        }
        versions() shouldContainExactly listOf(1, 2)
    }

    @Test
    fun `the first save needs no If-Match and answers version 1 as the ETag`() {
        put(TestProfiles.json(), null).andExpect {
            status { isOk() }
            header { string("ETag", ETagSupport.toETag(1)) }
            jsonPath("$.version") { value(1) }
        }
    }

    @Test
    fun `a save based on an older version is refused and stores nothing`() {
        put(TestProfiles.json())
        put(TestProfiles.json(reason = "Második"))

        put(TestProfiles.json(reason = "Régi alapon"), ETagSupport.toETag(1)).andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("web.etag.version_mismatch") }
        }
        versions() shouldContainExactly listOf(1, 2)
    }

    @Test
    fun `a save without If-Match once a profile exists is refused and stores nothing`() {
        put(TestProfiles.json())

        put(TestProfiles.json(reason = "Vakon"), null).andExpect {
            status { isEqualTo(428) }
            jsonPath("$.code") { value("web.etag.if_match_required") }
        }
        versions() shouldContainExactly listOf(1)
    }

    @Test
    fun `of two saves based on the same version, one is stored and the other is refused`() {
        put(TestProfiles.json())

        concurrently(TestProfiles.json(reason = "Párhuzamos"), ETagSupport.toETag(1)) shouldContainExactly listOf(200, 409)
        versions() shouldContainExactly listOf(1, 2)
    }

    @Test
    fun `of two first saves started together, one is stored and the other is refused`() {
        // Both saves must read "no profile yet" before either stores one: when one commits first,
        // the other meets a profile and is refused for its missing If-Match (428) instead, so the
        // race this test is about never happens. A table lock holds both at their insert until both
        // have read; released, one insert wins and the other loses the race (409).
        val statuses =
            dataSource.connection.use { lock ->
                lock.autoCommit = false
                lock.createStatement().use { it.execute("lock table profile_version in share row exclusive mode") }
                val save = { put(TestProfiles.json(), null).andReturn().response.status }
                val saves = listOf(CompletableFuture.supplyAsync(save), CompletableFuture.supplyAsync(save))
                Awaitility.await().atMost(Duration.ofSeconds(LOCK_WAIT_SECONDS)).until { insertsWaitingForTheLock() == 2 }
                lock.commit()
                saves.map { it.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS) }.sorted()
            }

        statuses shouldContainExactly listOf(200, 409)
        versions() shouldContainExactly listOf(1)
    }

    private fun insertsWaitingForTheLock(): Int =
        jdbc
            .sql(
                "select count(*) from pg_stat_activity where wait_event_type = 'Lock' and query ilike 'insert into %profile_version%'",
            ).query(Int::class.java)
            .single()

    @Test
    fun `overlapping periods are rejected with the core validation message`() {
        val overlapping =
            """[{"range":{"start":"2026-06-01","end":null},"value":"SECONDARY_JOB"},""" +
                """{"range":{"start":"2026-09-01","end":null},"value":"MAIN_JOB"}]"""

        put(TestProfiles.json(insurance = overlapping)).andExpect {
            status { isBadRequest() }
            jsonPath("$.detail") { value(org.hamcrest.Matchers.containsString("insurance: period starting 2026-09-01 overlaps")) }
        }
        count("profile_version") shouldBe 0
    }

    @Test
    fun `losing the second job retroactively after a return was submitted raises an alert and a self-revision question`() {
        put(TestProfiles.json())
        val q3 = filings.list(FilingKind.CONTRIBUTIONS_2658, false).first { it.periodStart.toString() == "2026-07-01" }
        filings.approve(q3.id, "WEB", "test", null)
        filings.markSubmitted(q3.id, "26-0001", "test")

        val changed =
            """[{"range":{"start":"2026-06-01","end":"2026-08-31"},"value":"SECONDARY_JOB"},""" +
                """{"range":{"start":"2026-09-01","end":null},"value":"MAIN_JOB"}]"""
        put(TestProfiles.json(insurance = changed, reason = "Megszűnt a munkaviszony")).andExpect { status { isOk() } }

        count("alert", "code = 'PROFILE_CHANGE_AFFECTS_SUBMITTED' and severity = 'CRITICAL'") shouldBe 1
        count("question", "kind = 'PROFILE_RETROACTIVE'") shouldBe 1
        // September now owes the minimum base, so the recomputed Q3 differs from what was submitted.
        filings.get(q3.id).state shouldBe FilingState.SUBMITTED
        count("filing", "kind = 'CONTRIBUTIONS_2658' and revises_filing_id = '${q3.id}'") shouldBe 1
    }

    @Test
    fun `the alert of a retroactive change names each affected return by its name and period, in the reader's language`() {
        put(TestProfiles.json())
        val q3 = filings.list(FilingKind.CONTRIBUTIONS_2658, false).first { it.periodStart.toString() == "2026-07-01" }
        filings.approve(q3.id, "WEB", "test", null)
        filings.markSubmitted(q3.id, "26-0001", "test")
        val changed =
            """[{"range":{"start":"2026-06-01","end":"2026-08-31"},"value":"SECONDARY_JOB"},""" +
                """{"range":{"start":"2026-09-01","end":null},"value":"MAIN_JOB"}]"""
        put(TestProfiles.json(insurance = changed, reason = "Megszűnt a munkaviszony"))

        fun alertText(language: String): String =
            JsonPath
                .read<List<String>>(
                    mockMvc
                        .get("/api/v1/alerts") { header("Accept-Language", language) }
                        .andReturn()
                        .response
                        .getContentAsString(Charsets.UTF_8),
                    "$.items[?(@.code == 'PROFILE_CHANGE_AFFECTS_SUBMITTED')].text.message",
                ).single()

        alertText("en") shouldContain "Contributions return 2026-07-01 – 2026-09-30"
        alertText("hu") shouldContain "Járulékbevallás, 2026-07-01 – 2026-09-30"
        alertText("en") shouldNotContain "CONTRIBUTIONS_2658"
    }

    private companion object {
        const val LOCK_WAIT_SECONDS = 30L
    }
}
