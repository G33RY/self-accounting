package hu.gergoimre.selfaccounting.app.invoice.api

import io.swagger.v3.oas.annotations.media.Schema
import java.util.UUID

/** One invoice line's asset mark, as the owner sets it on the invoice page. Each field left out is cleared. */
@Schema(description = "One invoice line's asset mark; a field left out is cleared")
data class InvoiceLineAssetMark(
    @field:Schema(description = "For a sale line: the asset it sells; null when it sells none")
    val soldAssetId: UUID? = null,
    @field:Schema(description = "The owner said the line is no asset")
    val notAsset: Boolean = false,
)
