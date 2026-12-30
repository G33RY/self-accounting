package hu.gergoimre.selfaccounting.app.platform.i18n

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The owner's official mailbox at the state (Ügyfélkapu tárhely), where NAV and other offices send
 * documents: English texts call it "your Ügyfélkapu storage" and give the Hungarian word in
 * brackets, never the bare Hungarian word or another name (the web app's catalogs say the same).
 */
class StorageWordingTest {
    @Test
    fun `English texts say your Ügyfélkapu storage (tárhely), never the bare Hungarian word`() {
        val english = Catalog.BASENAMES.flatMap { basename -> entries("${basename}_en.properties").entries }
        val offending =
            english
                .filter { (_, text) ->
                    UNTRANSLATED.containsMatchIn(text.replace(NAMED, ""))
                }.map { "${it.key}=${it.value}" }

        assertThat(offending).isEmpty()
        assertThat(Catalog.render("alert.NAV_NOTICE", mapOf("subject" to "Értesítés", "from" to "ugyfelkapu@nav.gov.hu"), Language.EN))
            .isEqualTo("A NAV notice arrived: \"Értesítés\" (ugyfelkapu@nav.gov.hu). Check your Ügyfélkapu storage (tárhely).")
    }

    private fun entries(name: String): Map<String, String> {
        val stream = javaClass.classLoader.getResourceAsStream(name) ?: error("$name is not on the classpath")
        val properties = java.util.Properties().apply { stream.reader(Charsets.UTF_8).use(::load) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    private companion object {
        val UNTRANSLATED = Regex("tárhely|storage space|your storage\\b", RegexOption.IGNORE_CASE)
        val NAMED = Regex("Ügyfélkapu storage \\(tárhely\\)")
    }
}
