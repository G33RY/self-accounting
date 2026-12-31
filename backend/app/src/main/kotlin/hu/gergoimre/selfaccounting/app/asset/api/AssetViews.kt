package hu.gergoimre.selfaccounting.app.asset.api

import hu.gergoimre.platform.core.money.Money
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** Where an asset stands: in use, sold by a live sale line, or disposed of by the owner. Never stored: SOLD follows the sale. */
enum class AssetStatus { IN_USE, SOLD, DISPOSED }

@Schema(description = "A purchase line an asset is made of, with the VAT it deducted in its own return")
data class AssetPurchaseLine(
    val invoiceId: UUID,
    val invoiceNumber: String?,
    val partnerName: String?,
    val lineNo: Int,
    val description: String?,
    val issueDate: LocalDate?,
    @field:Schema(description = "False when the invoice is cancelled or reversed by a confirmed storno")
    val live: Boolean,
    @field:Schema(description = "In HUF; null while it cannot be worked out, with the reason in deductedVatUnknown")
    val deductedVatHuf: Money?,
    @field:Schema(description = "The issue code that keeps the VAT unknown (e.g. INVOICE_NOT_REVIEWED), or LINE_CANCELLED")
    val deductedVatUnknown: String?,
)

@Schema(description = "The sale line that sells an asset")
data class AssetSale(
    val invoiceId: UUID,
    val invoiceNumber: String?,
    val partnerName: String?,
    val lineNo: Int,
    val description: String?,
    val issueDate: LocalDate?,
)

@Schema(description = "A link a NAV re-read could not carry to any of NAV's lines of the invoice")
data class AssetLostLink(
    val invoiceId: UUID,
    val invoiceNumber: String?,
    val direction: AssetLinkDirection,
    val recordedAt: Instant,
)

/** An asset of the register as the library shows it. */
data class AssetView(
    val id: AssetId,
    val name: String,
    val kind: CapitalAssetKind,
    val inUseFrom: YearMonth,
    @field:Schema(description = "The last month a change in the asset's use can still adjust its VAT (Áfa tv. 135. §)")
    val adjustmentPeriodEnd: YearMonth,
    val status: AssetStatus,
    val disposedOn: LocalDate?,
    val purchases: List<AssetPurchaseLine>,
    @field:Schema(description = "The VAT its live purchase lines deducted, in HUF; null while one of them is unknown")
    val deductedVatHuf: Money?,
    val deductedVatUnknown: String?,
    @field:Schema(description = "No purchase line of the asset stands: each is cancelled, reversed, unlinked or lost")
    val noLivePurchaseLine: Boolean,
    val sale: AssetSale?,
    val lostLinks: List<AssetLostLink>,
    @field:Schema(description = "The ETag: send it back as `If-Match` to change the asset")
    val version: Int,
)

/** A new asset, made of one purchase line. */
data class AssetCreate(
    val invoiceId: UUID? = null,
    val lineNo: Int? = null,
    val name: String? = null,
    val kind: CapitalAssetKind? = null,
    @field:Schema(description = "The month it was first put to its intended use, as yyyy-MM")
    val inUseFrom: YearMonth? = null,
)

/** A null field stays as it is; [disposed] false takes back a disposal, true needs [disposedOn]. */
data class AssetPatch(
    val name: String? = null,
    val kind: CapitalAssetKind? = null,
    val inUseFrom: YearMonth? = null,
    val disposed: Boolean? = null,
    val disposedOn: LocalDate? = null,
)

/** A further purchase line of an asset, such as an upgrade. */
data class AssetLineAdd(
    val invoiceId: UUID? = null,
    val lineNo: Int? = null,
)
