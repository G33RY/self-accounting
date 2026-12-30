package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.Tool
import hu.gergoimre.selfaccounting.app.extraction.api.ClaudeDocuments
import hu.gergoimre.selfaccounting.app.extraction.api.ExtractionException
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.platform.common.Json
import org.springframework.stereotype.Component

/** One main-sheet row of a '65 return as printed, thousand forints. */
data class VatRowRead(
    val row: String? = null,
    val base: String? = null,
    val tax: String? = null,
)

/** One monthly EV sheet of a 2658 return as printed: row 5 (szocho payable) and row 38 (TB payable), forints. */
data class ContributionMonthRead(
    val sheet: String? = null,
    val month: String? = null,
    val socialContributionTax: String? = null,
    val socialSecurity: String? = null,
)

/**
 * What Claude read from the accountant's return or NAV receipt, exactly as printed. Amounts are
 * strings so a misread value is rejected by the parser ([ReturnFigures.fromReading]); sums are code's.
 */
data class ReadReturn(
    val isTaxReturn: Boolean = false,
    val documentKind: String? = null,
    val formCode: String? = null,
    val periodStart: String? = null,
    val periodEnd: String? = null,
    val submissionRef: String? = null,
    val vatRows: List<VatRowRead> = emptyList(),
    val contributionMonths: List<ContributionMonthRead> = emptyList(),
    val localBusinessTax: String? = null,
    val unreadable: List<String> = emptyList(),
)

/** Reads the accountant's filed return; [ExtractionException] when reading is off or fails. */
interface ReturnReader {
    val enabled: Boolean

    fun read(
        bytes: ByteArray,
        mimeType: String,
        kind: FilingKind,
    ): ReadReturn
}

@Component
class ClaudeReturnReader(
    private val claude: ClaudeDocuments,
    private val json: Json,
) : ReturnReader {
    override val enabled: Boolean get() = claude.enabled

    override fun read(
        bytes: ByteArray,
        mimeType: String,
        kind: FilingKind,
    ): ReadReturn {
        val input = claude.read(bytes, mimeType, SYSTEM_PROMPT, TOOL, instruction(kind))
        return claude.toolInput(json, input, ReadReturn::class.java)
    }

    companion object {
        const val TOOL_NAME = "record_tax_return"

        private const val SYSTEM_PROMPT =
            "You read Hungarian tax returns (NAV ÁNYK/ONYA printouts) and NAV submission receipts (nyugta) for a sole trader's " +
                "bookkeeping. Copy values exactly as printed. Never guess, compute or add up a value: leave it out or null. " +
                "Amounts as plain integers without thousands separators, negative only when printed with a minus sign. " +
                "Dates as YYYY-MM-DD. List in unreadable what is printed but you cannot read with certainty."

        fun instruction(kind: FilingKind): String {
            val what =
                when (kind) {
                    FilingKind.VAT_RETURN -> {
                        "This should be a '65 VAT return (form code ending in 65). " +
                            "In vatRows give every main-sheet row (01–86) that has a " +
                            "value printed, with its base and tax columns in thousand forints as printed; leave out empty rows."
                    }

                    FilingKind.CONTRIBUTIONS_2658 -> {
                        "This should be a 2658 return (form code ending in 58). In contributionMonths give one entry per EV sheet " +
                            "(EV-01, EV-02, EV-03) with its month, row 5 column c (szociális hozzájárulási adó payable) " +
                            "and row 38 column c (társadalombiztosítási járulék payable), in forints as printed."
                    }

                    FilingKind.HIPA -> {
                        "This should be a local business tax (HIPA) return. " +
                            "In localBusinessTax give the year's tax (adóévi adó) in forints as printed."
                    }
                }
            return "Read this document and answer only by calling the $TOOL_NAME tool, exactly once. $what " +
                "A NAV receipt shows no amounts: then give only the form code, period and érkeztetési szám."
        }

        private fun str(description: String) = mapOf("type" to listOf("string", "null"), "description" to description)

        private val TOOL: Tool =
            Tool
                .builder()
                .name(TOOL_NAME)
                .description("Record what is printed on the tax return or receipt.")
                .inputSchema(
                    Tool.InputSchema
                        .builder()
                        .properties(
                            Tool.InputSchema.Properties
                                .builder()
                                .putAllAdditionalProperties(
                                    mapOf(
                                        "isTaxReturn" to
                                            mapOf("type" to "boolean", "description" to "True for a tax return or NAV's receipt of one."),
                                        "documentKind" to str("What the document is, e.g. bevallás, nyugta, levél."),
                                        "formCode" to str("The form code (nyomtatvány), e.g. 2765, 2758, 27HIPA."),
                                        "periodStart" to str("First day of the return's period."),
                                        "periodEnd" to str("Last day of the return's period."),
                                        "submissionRef" to str("NAV's érkeztetési szám (filing reference)."),
                                        "vatRows" to
                                            mapOf(
                                                "type" to "array",
                                                "items" to
                                                    mapOf(
                                                        "type" to "object",
                                                        "properties" to
                                                            mapOf(
                                                                "row" to str("Row number as printed, two digits, e.g. 01, 36, 84."),
                                                                "base" to str("Tax base column, thousand forints."),
                                                                "tax" to str("Tax column, thousand forints."),
                                                            ),
                                                    ),
                                            ),
                                        "contributionMonths" to
                                            mapOf(
                                                "type" to "array",
                                                "items" to
                                                    mapOf(
                                                        "type" to "object",
                                                        "properties" to
                                                            mapOf(
                                                                "sheet" to str("Sheet name, e.g. EV-01."),
                                                                "month" to str("The sheet's month, YYYY-MM."),
                                                                "socialContributionTax" to str("Row 5, column c, forints."),
                                                                "socialSecurity" to str("Row 38, column c, forints."),
                                                            ),
                                                    ),
                                            ),
                                        "localBusinessTax" to str("The year's local business tax, forints."),
                                        "unreadable" to
                                            mapOf(
                                                "type" to "array",
                                                "items" to mapOf("type" to "string"),
                                                "description" to "Rows or fields printed but not legible, e.g. 84.tax, EV-02 row 38.",
                                            ),
                                    ).mapValues { JsonValue.from(it.value) },
                                ).build(),
                        ).required(listOf("isTaxReturn"))
                        .build(),
                ).build()
    }
}
