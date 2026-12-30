package hu.gergoimre.selfaccounting.app.filing.internal.shadow

import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.core.Text
import io.swagger.v3.oas.annotations.media.Schema
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime

/** [AI_UNVERIFIED]: Claude read them from the attached return and the owner has not confirmed them. */
enum class FiguresVerification { AI_UNVERIFIED, OWNER_ENTERED }

/** Claude's last reading of the attached return. Figures are applied only when [problems] holds no blocking one. */
data class ReturnReading(
    val formCode: String?,
    val periodStart: LocalDate?,
    val periodEnd: LocalDate?,
    val submissionRef: String?,
    @field:Schema(description = "What Claude read, before validation; keys as in figures.")
    val figures: Map<String, BigDecimal>,
    @field:Schema(description = "Why the reading was not (fully) applied: wrong form or period, unreadable rows.")
    val problems: List<Text>,
    @field:Schema(description = "False when a problem kept the figures from being recorded.")
    val applied: Boolean,
)

/** What the accountant filed for one period, typed by the owner or read from their return. */
data class AccountantFigures(
    val kind: FilingKind,
    val periodStart: LocalDate,
    val periodEnd: LocalDate,
    @field:Schema(
        description =
            "Figure key → amount in [unit]. VAT: `<row>.base` / `<row>.tax` (e.g. `84.tax`); " +
                "2658: `TB`, `SZOCHO`, `SZJA`; HIPA: `tax`.",
    )
    val figures: Map<String, BigDecimal>,
    val unit: FigureUnit,
    val verification: FiguresVerification,
    @field:Schema(description = "The accountant's return, ÁNYK PDF or NAV receipt, stored under documents.")
    val documentId: DocumentId?,
    @field:Schema(description = "NAV's érkeztetési szám of the accountant's return.")
    val submissionRef: String?,
    val reading: ReturnReading?,
    val recordedBy: String,
    val recordedAt: OffsetDateTime,
    @field:Schema(description = "The ETag: how many times the figures were written (a period with none recorded is at 0)")
    val version: Int = NONE_RECORDED,
) {
    companion object {
        /** The version of a period with no figures recorded: its first write makes it 1. */
        const val NONE_RECORDED = 0

        fun versionOf(recorded: AccountantFigures?): Int = recorded?.version ?: NONE_RECORDED
    }
}
