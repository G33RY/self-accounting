package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.core.Text
import io.swagger.v3.oas.annotations.media.Schema
import java.util.UUID

enum class ImpactOutcome { RECOMPUTED, SELF_REVISION_NEEDED, UNCHANGED }

/** What a correction did to the returns: one entry per new version, or one UNCHANGED entry. */
@Schema(description = "A return affected by an invoice change")
data class FilingImpact(
    val outcome: ImpactOutcome,
    @field:Schema(description = "The new version of the return") val filingId: UUID?,
    @field:Schema(description = "The self-revision alert, for SELF_REVISION_NEEDED") val alertId: AlertId?,
    @field:Schema(description = "The return, e.g. \"VAT return (form 2665) 2026-11-01 – 2026-11-30\"") val label: Text?,
    val message: Text,
)

/**
 * Recomputes the returns an invoice change affects, at once, so the owner sees the impact in the
 * answer (the filing module implements it; invoice cannot depend on filing).
 */
interface InvoiceImpactAssessor {
    fun recompute(
        invoiceId: InvoiceId,
        actor: String,
    ): List<FilingImpact>
}
