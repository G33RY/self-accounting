package hu.gergoimre.selfaccounting.app.asset.internal

import hu.gergoimre.platform.core.money.sum
import hu.gergoimre.selfaccounting.app.asset.api.Asset
import hu.gergoimre.selfaccounting.app.asset.api.AssetCreate
import hu.gergoimre.selfaccounting.app.asset.api.AssetDeduction
import hu.gergoimre.selfaccounting.app.asset.api.AssetDeductions
import hu.gergoimre.selfaccounting.app.asset.api.AssetError
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetInvoiceLine
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineAdd
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.asset.api.AssetLines
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkWriter
import hu.gergoimre.selfaccounting.app.asset.api.AssetLostLink
import hu.gergoimre.selfaccounting.app.asset.api.AssetPatch
import hu.gergoimre.selfaccounting.app.asset.api.AssetPurchaseLine
import hu.gergoimre.selfaccounting.app.asset.api.AssetSale
import hu.gergoimre.selfaccounting.app.asset.api.AssetStatus
import hu.gergoimre.selfaccounting.app.asset.api.AssetView
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditEntry
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.core.money.Forint
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.util.UUID

/**
 * The owner's VAT asset register (tárgyi eszköz, Áfa tv. 259. § 21.; the owner's decision of 2026-12-31: "a full
 * asset library"). An asset is made of purchase lines and sold by at most one live sale line; each change is in the
 * asset's history and works out the returns of its invoices again.
 */
@Component
class AssetLibrary(
    private val repository: AssetRepository,
    private val lines: AssetLines,
    private val links: AssetLinkWriter,
    private val deductions: AssetDeductions,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    /** Every asset, oldest in use first. */
    fun list(): List<AssetView> = views(repository.all())

    fun get(id: AssetId): AssetView = views(listOf(existing(id))).single()

    /** The asset's changes, newest first. */
    fun history(id: AssetId): List<AuditEntry> = audit.ofSubject(SUBJECT, existing(id).id, HISTORY_LIMIT)

    /** A new asset made of line [AssetCreate.lineNo] of purchase [AssetCreate.invoiceId]. */
    fun create(
        request: AssetCreate,
        actor: String,
    ): AssetView {
        val ref = ref(request.invoiceId, request.lineNo)
        val asset =
            Asset(
                AssetId(Ids.newId(clock)),
                validName(request.name),
                request.kind ?: throw AssetError.KIND_REQUIRED.exception(),
                request.inUseFrom ?: throw AssetError.IN_USE_FROM_REQUIRED.exception(),
                null,
                1,
                clock.instant(),
            )
        tx.executeWithoutResult {
            repository.insert(asset)
            links.link(asset.id, ref, AssetLinkDirection.PURCHASE)
            audit.record(actor, AuditAction.ASSET_CHANGED, SUBJECT, asset.id, mapOf("created" to fields(asset), "line" to ref))
        }
        links.changed(listOf(ref.invoiceId), actor)
        return get(asset.id)
    }

    /** Renames, re-dates, re-kinds or disposes of asset [id], only while it is at the version the owner saw. */
    fun patch(
        id: AssetId,
        patch: AssetPatch,
        actor: String,
        ifMatch: IfMatch,
    ): AssetView {
        tx.executeWithoutResult {
            val current = existing(id)
            ifMatch.check(current.version)
            val disposedOn =
                when (patch.disposed) {
                    true -> patch.disposedOn ?: throw AssetError.DISPOSED_ON_REQUIRED.exception()
                    false -> null
                    null -> current.disposedOn
                }
            if (patch.disposed == true && sold(id)) throw AssetError.SOLD_NOT_DISPOSABLE.exception("id" to id)
            val updated =
                current.copy(
                    name = patch.name?.let(::validName) ?: current.name,
                    kind = patch.kind ?: current.kind,
                    inUseFrom = patch.inUseFrom ?: current.inUseFrom,
                    disposedOn = disposedOn,
                )
            if (!repository.update(updated, current.version)) IfMatch.lostRace(current.version)
            audit.record(actor, AuditAction.ASSET_CHANGED, SUBJECT, id, mapOf("before" to fields(current), "after" to fields(updated)))
        }
        links.changed(invoicesOf(id), actor)
        return get(id)
    }

    /** Deletes an asset entered by mistake; refused once a live sale names it or the owner answered its sale's question. */
    fun delete(
        id: AssetId,
        actor: String,
    ) {
        val touched =
            checkNotNull(
                tx.execute {
                    val asset = existing(id)
                    val named = lines.naming(listOf(id))
                    if (named.any { it.direction == AssetLinkDirection.SALE && it.live } || deductions.saleAnswered(id)) {
                        throw AssetError.IN_USE.exception("id" to id)
                    }
                    named.forEach { links.unlink(id, it.ref) }
                    repository.delete(id)
                    audit.record(actor, AuditAction.ASSET_CHANGED, SUBJECT, id, mapOf("deleted" to fields(asset)))
                    named.map { it.ref.invoiceId }.distinct()
                },
            ) { "the transaction returned nothing" }
        links.changed(touched, actor)
    }

    /** Adds a further purchase line to asset [id], such as an upgrade. */
    fun addLine(
        id: AssetId,
        request: AssetLineAdd,
        actor: String,
    ): AssetView {
        val ref = ref(request.invoiceId, request.lineNo)
        tx.executeWithoutResult {
            existing(id)
            links.link(id, ref, AssetLinkDirection.PURCHASE)
            audit.record(actor, AuditAction.ASSET_CHANGED, SUBJECT, id, mapOf("lineAdded" to ref))
        }
        links.changed(listOf(ref.invoiceId), actor)
        return get(id)
    }

    /** Takes line [ref] off asset [id]. */
    fun removeLine(
        id: AssetId,
        ref: AssetLineRef,
        actor: String,
    ): AssetView {
        tx.executeWithoutResult {
            existing(id)
            links.unlink(id, ref)
            audit.record(actor, AuditAction.ASSET_CHANGED, SUBJECT, id, mapOf("lineRemoved" to ref))
        }
        links.changed(listOf(ref.invoiceId), actor)
        return get(id)
    }

    /** The owner settles a link a NAV re-read lost on [invoiceId] without linking a line again. */
    fun dismissLostLink(
        id: AssetId,
        invoiceId: UUID,
        actor: String,
    ): AssetView {
        tx.executeWithoutResult {
            existing(id)
            if (repository.clearLost(id, invoiceId) == 0) {
                throw AssetError.LOST_LINK_NOT_FOUND.exception("id" to id, "invoiceId" to invoiceId)
            }
            audit.record(actor, AuditAction.ASSET_CHANGED, SUBJECT, id, mapOf("lostLinkDismissed" to invoiceId))
        }
        links.changed(listOf(invoiceId), actor)
        return get(id)
    }

    private fun existing(id: AssetId): Asset = repository.find(id) ?: throw AssetError.NOT_FOUND.exception("id" to id)

    private fun sold(id: AssetId) = lines.naming(listOf(id)).any { it.direction == AssetLinkDirection.SALE && it.live }

    private fun invoicesOf(id: AssetId) = lines.naming(listOf(id)).map { it.ref.invoiceId }.distinct()

    private fun views(assets: List<Asset>): List<AssetView> {
        if (assets.isEmpty()) return emptyList()
        val named = lines.naming(assets.map { it.id }).groupBy { it.assetId }
        val deducted =
            deductions.of(
                named.values
                    .flatten()
                    .filter { it.direction == AssetLinkDirection.PURCHASE && it.live }
                    .map { it.ref },
            )
        val ids = assets.map { it.id }.toSet()
        val lost = repository.lostLinks().filter { it.assetId in ids }
        val numbers = lines.invoiceNumbers(lost.map { it.invoiceId })
        val lostOf = lost.groupBy { it.assetId }
        return assets.map { asset ->
            val own = named[asset.id].orEmpty()
            val purchases = own.filter { it.direction == AssetLinkDirection.PURCHASE }.map { purchase(it, deducted) }
            val sale = own.firstOrNull { it.direction == AssetLinkDirection.SALE && it.live }
            val live = purchases.filter { it.live }
            val unknown = live.firstNotNullOfOrNull { it.deductedVatUnknown }
            AssetView(
                id = asset.id,
                name = asset.name,
                kind = asset.kind,
                inUseFrom = asset.inUseFrom,
                adjustmentPeriodEnd = asset.kind.lastAdjustmentMonth(asset.inUseFrom),
                status =
                    when {
                        sale != null -> AssetStatus.SOLD
                        asset.disposedOn != null -> AssetStatus.DISPOSED
                        else -> AssetStatus.IN_USE
                    },
                disposedOn = asset.disposedOn,
                purchases = purchases,
                deductedVatHuf = if (unknown != null) null else live.map { checkNotNull(it.deductedVatHuf) }.sum(Forint.HUF),
                deductedVatUnknown = unknown,
                noLivePurchaseLine = live.isEmpty(),
                sale =
                    sale?.let {
                        AssetSale(
                            it.ref.invoiceId,
                            it.invoiceNumber,
                            it.partnerName,
                            it.ref.lineNo,
                            it.description,
                            it.issueDate,
                        )
                    },
                lostLinks =
                    lostOf[asset.id].orEmpty().map {
                        AssetLostLink(
                            it.invoiceId,
                            numbers[it.invoiceId],
                            it.direction,
                            it.recordedAt,
                        )
                    },
                version = asset.version,
            )
        }
    }

    private fun purchase(
        line: AssetInvoiceLine,
        deducted: Map<AssetLineRef, AssetDeduction>,
    ): AssetPurchaseLine {
        val deduction = deducted[line.ref]
        return AssetPurchaseLine(
            invoiceId = line.ref.invoiceId,
            invoiceNumber = line.invoiceNumber,
            partnerName = line.partnerName,
            lineNo = line.ref.lineNo,
            description = line.description,
            issueDate = line.issueDate,
            live = line.live,
            deductedVatHuf = if (line.live) deduction?.deductedVatHuf else null,
            deductedVatUnknown = if (line.live) deduction?.unknownReason else LINE_CANCELLED,
        )
    }

    private fun ref(
        invoiceId: UUID?,
        lineNo: Int?,
    ): AssetLineRef =
        AssetLineRef(
            invoiceId ?: throw AssetError.LINE_REQUIRED.exception(),
            lineNo ?: throw AssetError.LINE_REQUIRED.exception(),
        )

    private fun validName(name: String?): String {
        val trimmed = name?.trim()?.takeIf { it.isNotEmpty() } ?: throw AssetError.NAME_REQUIRED.exception()
        if (trimmed.length > MAX_NAME) throw AssetError.NAME_TOO_LONG.exception("max" to MAX_NAME)
        return trimmed
    }

    private fun fields(asset: Asset) =
        mapOf("name" to asset.name, "kind" to asset.kind, "inUseFrom" to asset.inUseFrom, "disposedOn" to asset.disposedOn)

    private companion object {
        const val SUBJECT = "asset"
        const val HISTORY_LIMIT = 200
        const val MAX_NAME = 200

        /** Why a cancelled or reversed purchase line shows no deducted VAT. */
        const val LINE_CANCELLED = "LINE_CANCELLED"
    }
}
