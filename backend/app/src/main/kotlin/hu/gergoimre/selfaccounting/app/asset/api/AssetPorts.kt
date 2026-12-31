package hu.gergoimre.selfaccounting.app.asset.api

import hu.gergoimre.platform.core.money.Money
import java.time.LocalDate
import java.util.UUID

/** One invoice line, by its stable key: the invoice and the line's number on it. */
data class AssetLineRef(
    val invoiceId: UUID,
    val lineNo: Int,
)

/** An invoice line that names an asset, as the invoice module holds it. */
data class AssetInvoiceLine(
    val assetId: AssetId,
    val direction: AssetLinkDirection,
    val ref: AssetLineRef,
    val invoiceNumber: String?,
    val partnerName: String?,
    val description: String?,
    val issueDate: LocalDate?,
    /** False when the invoice is cancelled, or reversed by a confirmed storno: the line then counts as no link. */
    val live: Boolean,
)

/** The invoice lines of the asset register, read from the invoice module, which sits above this one. */
interface AssetLines {
    /** Every line that names one of [assetIds], live or not, by invoice date, number and line. */
    fun naming(assetIds: Collection<AssetId>): List<AssetInvoiceLine>

    /** The printed number of each of [invoiceIds] that exists. */
    fun invoiceNumbers(invoiceIds: Collection<UUID>): Map<UUID, String?>
}

/**
 * Writes the links of invoice lines to assets, implemented by the invoice module. [link] and [unlink] write in the
 * caller's transaction, move the invoice's version on and say so in the invoice's history as done by [actor];
 * [changed] then works out the returns again.
 */
interface AssetLinkWriter {
    /**
     * Links line [ref] to [assetId] as [direction]; refused when the line is not that kind of line, already names
     * an asset or is marked as no asset, or when the asset is sold.
     */
    fun link(
        assetId: AssetId,
        ref: AssetLineRef,
        direction: AssetLinkDirection,
        actor: String,
    )

    /** Takes [assetId] off line [ref]; refused when the line does not name it. */
    fun unlink(
        assetId: AssetId,
        ref: AssetLineRef,
        actor: String,
    )

    /** Assets of [invoiceIds] changed: their returns are worked out again (a filed one gets a revising version). */
    fun changed(
        invoiceIds: Collection<UUID>,
        actor: String,
    )
}

/** What an asset line deducted: the VAT in forints, or null with the reason it cannot be worked out yet. */
data class AssetDeduction(
    val deductedVatHuf: Money?,
    val unknownReason: String?,
)

/** The VAT side of the asset register, implemented by the filing module. */
interface AssetDeductions {
    /** The VAT each of [lines] deducted in its own return; a line whose return cannot count it yet is null with a reason. */
    fun of(lines: Collection<AssetLineRef>): Map<AssetLineRef, AssetDeduction>

    /** The owner answered the VAT question of a sale of [assetId]: the asset can no longer be deleted. */
    fun saleAnswered(assetId: AssetId): Boolean
}
