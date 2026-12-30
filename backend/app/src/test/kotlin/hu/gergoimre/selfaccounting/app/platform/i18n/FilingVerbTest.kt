package hu.gergoimre.selfaccounting.app.platform.i18n

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Hungarian texts say "beküld" (Beküldés, beküldve, küldd be) for filing a return, as the NAV
 * submission does, never "bead" (Beadás, beadva, add be); the web app's catalogs say the same.
 */
class FilingVerbTest {
    @Test
    fun `Hungarian texts say beküld for filing a return, never bead`() {
        val hungarian = Catalog.BASENAMES.flatMap { basename -> entries("${basename}_hu.properties").entries }
        val offending = hungarian.filter { (_, text) -> OLD_VERB.containsMatchIn(text) }.map { "${it.key}=${it.value}" }

        assertThat(offending).isEmpty()
        assertThat(Catalog.render("filing.state.SUBMITTED", emptyMap(), Language.HU)).isEqualTo("beküldve")
        assertThat(Catalog.render("obligation.done.submittedAndPaid", emptyMap(), Language.HU)).isEqualTo("beküldve és befizetve")
    }

    private fun entries(name: String): Map<String, String> {
        val stream = javaClass.classLoader.getResourceAsStream(name) ?: error("$name is not on the classpath")
        val properties = java.util.Properties().apply { stream.reader(Charsets.UTF_8).use(::load) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    private companion object {
        /** "Beadás" and its verb forms (beadva, beadott, add be, adja be …), and "beküldött" with the wrong suffix. */
        val OLD_VERB =
            Regex(
                "bead|be van adva|küldöttnak|\\b(ad|add|adod|adom|adja|adta|adták|adhatod|adható) be\\b",
                RegexOption.IGNORE_CASE,
            )
    }
}
