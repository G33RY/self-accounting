package hu.gergoimre.selfaccounting.app.asset.internal

import hu.gergoimre.selfaccounting.app.asset.api.ASSET_AUDIT_SUBJECT
import hu.gergoimre.selfaccounting.app.asset.api.Asset
import hu.gergoimre.selfaccounting.app.asset.api.AssetCreate
import hu.gergoimre.selfaccounting.app.asset.api.AssetDeductions
import hu.gergoimre.selfaccounting.app.asset.api.AssetError
import hu.gergoimre.selfaccounting.app.asset.api.AssetId
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineAdd
import hu.gergoimre.selfaccounting.app.asset.api.AssetLineRef
import hu.gergoimre.selfaccounting.app.asset.api.AssetLines
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkDirection
import hu.gergoimre.selfaccounting.app.asset.api.AssetLinkWriter
import hu.gergoimre.selfaccounting.app.asset.api.AssetPatch
import hu.gergoimre.selfaccounting.app.asset.api.AssetView
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditEntry
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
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
    private val views: AssetViews,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
    private val clock: Clock,
) {
    /** Every asset, oldest in use first. */
    fun list(): List<AssetView> = views.of(repository.all())

    fun get(id: AssetId): AssetView = views.of(listOf(existing(id))).single()

    /** The asset's changes, newest first. */
    fun history(id: AssetId): List<AuditEntry> = audit.ofSubject(ASSET_AUDIT_SUBJECT, existing(id).id, HISTORY_LIMIT)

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
            links.link(asset.id, ref, AssetLinkDirection.PURCHASE, actor)
            record(actor, AuditAction.ASSET_CREATED, asset.id, fields(asset) + line(ref))
        }
        links.changed(listOf(ref.invoiceId), actor)
        return get(asset.id)
    }

    /**
     * Renames, re-dates, re-kinds or disposes of asset [id], only while it is at the version the owner saw. A patch
     * that changes nothing writes nothing.
     */
    fun patch(
        id: AssetId,
        patch: AssetPatch,
        actor: String,
        ifMatch: IfMatch,
    ): AssetView {
        val changed = tx.execute { patched(id, patch, actor, ifMatch) } == true
        if (changed) links.changed(invoicesOf(id), actor)
        return get(id)
    }

    /** Writes [patch] on asset [id] in the caller's transaction; false when it changes nothing. */
    private fun patched(
        id: AssetId,
        patch: AssetPatch,
        actor: String,
        ifMatch: IfMatch,
    ): Boolean {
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
        if (updated == current) return false
        if (!repository.update(updated, current.version)) IfMatch.lostRace(current.version)
        record(actor, patchAction(current, updated), id, mapOf("changes" to changes(current, updated)))
        return true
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
                    if (named.any { line -> line.direction == AssetLinkDirection.SALE && line.live } || deductions.saleAnswered(id)) {
                        throw AssetError.IN_USE.exception("id" to id)
                    }
                    named.forEach { line -> links.unlink(id, line.ref, actor) }
                    repository.delete(id)
                    record(actor, AuditAction.ASSET_DELETED, id, fields(asset))
                    named.map { line -> line.ref.invoiceId }.distinct()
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
            links.link(id, ref, AssetLinkDirection.PURCHASE, actor)
            record(actor, AuditAction.ASSET_LINE_ADDED, id, line(ref))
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
            links.unlink(id, ref, actor)
            record(actor, AuditAction.ASSET_LINE_REMOVED, id, line(ref))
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
            record(actor, AuditAction.ASSET_LOST_LINK_DISMISSED, id, mapOf("invoiceId" to invoiceId))
        }
        links.changed(listOf(invoiceId), actor)
        return get(id)
    }

    private fun existing(id: AssetId): Asset = repository.find(id) ?: throw AssetError.NOT_FOUND.exception("id" to id)

    private fun sold(id: AssetId) = lines.naming(listOf(id)).any { it.direction == AssetLinkDirection.SALE && it.live }

    private fun invoicesOf(id: AssetId) = lines.naming(listOf(id)).map { it.ref.invoiceId }.distinct()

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

    /** An asset's fields as the audit log words them (`audit.detail.<key>`, `field.<key>`). */
    private fun fields(asset: Asset): Map<String, Any?> =
        mapOf("assetName" to asset.name, "assetKind" to asset.kind, "inUseFrom" to asset.inUseFrom, "disposedOn" to asset.disposedOn)

    /** The fields that differ, each with its value before and after, as the audit log's `changes` detail. */
    private fun changes(
        before: Asset,
        after: Asset,
    ): Map<String, Map<String, Any?>> {
        val old = fields(before)
        return fields(after)
            .filter { (field, value) -> old[field] != value }
            .mapValues { (field, value) -> mapOf("before" to old[field], "after" to value) }
    }

    private fun line(ref: AssetLineRef): Map<String, Any?> = mapOf("invoiceId" to ref.invoiceId, "line" to ref.lineNo)

    private fun record(
        actor: String,
        action: AuditAction,
        id: AssetId,
        details: Map<String, Any?>,
    ) = audit.record(actor, action, ASSET_AUDIT_SUBJECT, id, details)

    private companion object {
        const val HISTORY_LIMIT = 200
        const val MAX_NAME = 200
    }
}

/** Setting the disposal day and clearing it are changes of their own; anything else changes the details. */
private fun patchAction(
    before: Asset,
    after: Asset,
): AuditAction =
    when {
        before.disposedOn == null && after.disposedOn != null -> AuditAction.ASSET_DISPOSED
        before.disposedOn != null && after.disposedOn == null -> AuditAction.ASSET_DISPOSAL_TAKEN_BACK
        else -> AuditAction.ASSET_CHANGED
    }
