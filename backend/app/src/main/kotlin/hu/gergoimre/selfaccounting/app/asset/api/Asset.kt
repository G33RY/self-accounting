package hu.gergoimre.selfaccounting.app.asset.api

import hu.gergoimre.platform.core.error.ErrorType
import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.selfaccounting.core.vat.CapitalAssetKind
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** An entry of the VAT asset register. */
@JvmInline
value class AssetId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}

/**
 * An asset as the owner recorded it: what it is, whether it is property (Áfa tv. 135. § (1): 240 months) or another
 * asset, the month it was first put to its intended use, and the day it was disposed of, if it was.
 */
data class Asset(
    val id: AssetId,
    val name: String,
    val kind: CapitalAssetKind,
    val inUseFrom: YearMonth,
    val disposedOn: LocalDate?,
    val version: Int,
    val createdAt: Instant,
)

/** Which side of an asset an invoice line is: one it was bought (or upgraded) with, or the one that sells it. */
enum class AssetLinkDirection { PURCHASE, SALE }

/** A link a NAV re-read could not carry to any of NAV's lines of [invoiceId]. */
data class LostAssetLink(
    val assetId: AssetId,
    val invoiceId: UUID,
    val direction: AssetLinkDirection,
    val recordedAt: Instant,
)

/**
 * The asset module's errors. Each code is a catalog key of messages_*.properties: the problem's `detail` is
 * that entry in the request's language, and the frontend matches on the code.
 */
enum class AssetError(
    override val code: String,
    override val status: Int,
) : ErrorType {
    NOT_FOUND("error.asset.notFound", 404),
    NAME_REQUIRED("error.asset.nameRequired", 400),
    NAME_TOO_LONG("error.asset.nameTooLong", 400),
    IN_USE_FROM_REQUIRED("error.asset.inUseFromRequired", 400),
    KIND_REQUIRED("error.asset.kindRequired", 400),
    LINE_REQUIRED("error.asset.lineRequired", 400),
    DISPOSED_ON_REQUIRED("error.asset.disposedOnRequired", 400),
    SOLD_NOT_DISPOSABLE("error.asset.soldNotDisposable", 400),
    IN_USE("error.asset.inUse", 409),
    LOST_LINK_NOT_FOUND("error.asset.lostLinkNotFound", 404),
    LINE_NOT_FOUND("error.asset.lineNotFound", 404),
    PURCHASE_LINE_ONLY("error.asset.purchaseLineOnly", 400),
    SALE_LINE_ONLY("error.asset.saleLineOnly", 400),
    LINE_TAKEN("error.asset.lineTaken", 400),
    LINE_NOT_ASSET("error.asset.lineNotAsset", 400),
    LINE_NOT_LINKED("error.asset.lineNotLinked", 400),
    ALREADY_SOLD("error.asset.alreadySold", 400),
    UNKNOWN("error.asset.unknown", 400),
}
