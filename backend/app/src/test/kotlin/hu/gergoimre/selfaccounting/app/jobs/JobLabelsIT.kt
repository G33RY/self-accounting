package hu.gergoimre.selfaccounting.app.jobs

import hu.gergoimre.selfaccounting.app.IntegrationTest
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * Settings › Scheduled jobs names every job in words: the frontend's `jobName` catalog
 * (`frontend/src/i18n/messages/labels.ts`, English then Hungarian) has a label for every job the
 * app registers, so a new job never shows its code.
 */
class JobLabelsIT : IntegrationTest() {
    private val labels: Path = Path.of("../../frontend/src/i18n/messages/labels.ts")

    /** The keys of each `jobName: { … }` block, in catalog order (English, Hungarian). */
    private fun labelledJobs(): List<Set<String>> {
        check(Files.exists(labels)) { "The frontend's label catalog is not at ${labels.toAbsolutePath()}" }
        val block = Regex("""\bjobName: \{([^}]*)}""")
        val key = Regex("""^\s*'?([a-z0-9-]+)'?\s*:""", RegexOption.MULTILINE)
        return block.findAll(Files.readString(labels)).map { m -> key.findAll(m.groupValues[1]).map { it.groupValues[1] }.toSet() }.toList()
    }

    @Test
    fun `every registered job has a label in English and Hungarian`() {
        val body =
            mockMvc
                .get("/api/v1/jobs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val jobs = json.mapper.readTree(body)
        val registered = (0 until jobs.size()).map { jobs[it]["name"].asString() }.toSet()

        val catalogs = labelledJobs()
        catalogs shouldHaveSize 2
        catalogs.forEach { labelled -> labelled shouldContainAll registered }
    }

    /** The server's own texts (a missed or failed run's alert, Telegram) name a job as Settings does. */
    @Test
    fun `every registered job has a name in the server's catalogs, English and Hungarian`() {
        val body =
            mockMvc
                .get("/api/v1/jobs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        val jobs = json.mapper.readTree(body)
        val registered = (0 until jobs.size()).map { jobs[it]["name"].asString() }

        for (tag in listOf("en", "hu")) {
            val catalog = Properties().apply { load(Files.newBufferedReader(Path.of("src/main/resources/messages_$tag.properties"))) }
            registered.filterNot { catalog.containsKey("job.name.$it") } shouldHaveSize 0
        }
    }
}
