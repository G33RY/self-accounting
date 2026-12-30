package hu.gergoimre.selfaccounting.app.filing

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.Properties

/**
 * The Hungarian texts of NAV submission (Telegram, alerts, issues, errors, audit, the panel's server
 * texts) use one word for filing, "Beküldés", and spell the return "ÁFA-bevallás" as the page title does.
 */
class NavSubmissionWordingTest {
    private val hu = catalog("hu")
    private val en = catalog("en")

    private fun catalog(language: String): Map<String, String> {
        val stream = NavSubmissionWordingTest::class.java.classLoader.getResourceAsStream("messages_$language.properties")!!
        val properties = Properties().apply { stream.reader(Charsets.UTF_8).use(::load) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    private val navSubmissionTexts =
        hu.filterKeys { key ->
            NAV_SUBMISSION_PREFIXES.any { key.startsWith(it) } || key in NAV_SUBMISSION_KEYS
        }

    @Test
    fun `the Hungarian NAV submission texts say Beküldés and ÁFA-bevallás`() {
        navSubmissionTexts.filterValues { OLD_WORDING.containsMatchIn(it) }.map { (k, v) -> "$k=$v" }.shouldBeEmpty()
        hu["filing.navDocument.VAT_DECLARATION"] shouldBe "ÁFA-bevallás"
    }

    @Test
    fun `a failed NAV check's alert says to correct the cause and let the app make a new version, not to approve again`() {
        en["alert.EAFA_ABORTED"] shouldBe
            "NAV's check of the {document@filing.navDocument} for {kind@filing.kind} {periodStart} – {periodEnd} failed. " +
            "Nothing was filed; correct what NAV names; the app then makes a new version of the return " +
            "for you to approve and sends it to NAV for checking. Or file it by hand."
        hu["alert.EAFA_ABORTED"] shouldBe
            "A NAV ellenőrzése sikertelen: {document@filing.navDocument}, {kind@filing.kind} {periodStart} – {periodEnd}. " +
            "Semmi nincs beküldve; javítsd, amit a NAV megnevez; az app ezután új verziót készít a bevallásból, " +
            "amelyet jóváhagysz, és elküldi a NAV-nak ellenőrzésre. Vagy küldd be kézzel."
    }

    private companion object {
        val NAV_SUBMISSION_PREFIXES =
            listOf(
                "alert.EAFA_",
                "audit.action.EAFA_",
                "issue.EAFA_",
                "telegram.eafa.",
                "telegram.button.nav",
                "filing.nav.",
                "filing.navDocument.",
                "error.filing.nav.",
            )
        val NAV_SUBMISSION_KEYS = setOf("filing.cause.eafaApproved", "issue.RULES_MISSING.selfCheckSurcharge", "job.result.eafa")

        /** "Beadás" and its verb forms (beadva, add be, beadod …), and the spelling "áfabevallás". */
        val OLD_WORDING =
            Regex(
                "bead|be van adva|küldöttnak|\\b(ad|add|adod|adom|adja|adta|adták|adhatod|adható) be\\b|áfabevallás",
                RegexOption.IGNORE_CASE,
            )
    }
}
