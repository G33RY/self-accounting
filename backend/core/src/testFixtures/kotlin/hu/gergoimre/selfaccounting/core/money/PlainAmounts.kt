package hu.gergoimre.selfaccounting.core.money

/**
 * A catalog pattern that writes an amount without a money placeholder: a unit or a currency beside
 * a plain number placeholder, or (in English) a figure written the Hungarian way, "5 000 Ft".
 */
object PlainAmounts {
    private const val PLAIN = """\{(?!account\b)[A-Za-z][A-Za-z0-9_]*(?:#num)?}"""
    private val patterns =
        listOf(
            Regex("""$PLAIN[\s\u00A0]*(?:Ft|HUF|forints?\b|e Ft|ezer Ft|thousand)"""),
            Regex("""(?:HUF|Ft)[\s\u00A0]*$PLAIN"""),
            Regex("""$PLAIN[\s\u00A0]*\{[A-Za-z]*[cC]urrency}"""),
        )
    private val hungarianFigure = Regex("""\d[\d\s\u00A0]* Ft\b""")

    fun found(
        pattern: String,
        english: Boolean,
    ): Boolean = patterns.any { it.containsMatchIn(pattern) } || (english && hungarianFigure.containsMatchIn(pattern))
}
