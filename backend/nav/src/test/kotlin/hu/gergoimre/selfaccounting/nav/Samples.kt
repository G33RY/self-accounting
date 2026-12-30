package hu.gergoimre.selfaccounting.nav

/** Access to the NAV sample files in src/test/resources/nav-samples (see SOURCES.md there). */
object Samples {
    fun bytes(name: String): ByteArray =
        Samples::class.java.classLoader
            .getResourceAsStream("nav-samples/$name")
            ?.use { it.readBytes() }
            ?: error("missing test resource nav-samples/$name")

    fun text(name: String): String = String(bytes(name), Charsets.UTF_8)

    /** Text content of the first `<tag ...>value</tag>`. */
    fun tag(
        xml: String,
        tag: String,
    ): String =
        Regex("<$tag(?:\\s[^>]*)?>([^<]*)</$tag>")
            .find(xml)
            ?.groupValues
            ?.get(1)
            ?.trim() ?: error("no <$tag> in sample")

    /** Value of a commented-out `<!--<name>value</name>-->` hint, as NAV's API samples carry the signing key. */
    fun comment(
        xml: String,
        name: String,
    ): String =
        Regex("<!--\\s*<$name>([^<]*)</$name>\\s*-->")
            .find(xml)
            ?.groupValues
            ?.get(1)
            ?.trim() ?: error("no <!--<$name>--> in sample")
}
