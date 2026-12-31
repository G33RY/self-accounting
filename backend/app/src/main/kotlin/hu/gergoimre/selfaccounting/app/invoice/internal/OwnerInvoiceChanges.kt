package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionKind
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.invoice.api.AppliedReading
import hu.gergoimre.selfaccounting.app.invoice.api.ClassificationStatus
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceData
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceFields
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoicePatch
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceProposalId
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceStatus
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceUpdate
import hu.gergoimre.selfaccounting.app.invoice.api.Invoices
import hu.gergoimre.selfaccounting.app.platform.common.contentKey
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate

/** The owner's changes to an invoice: a correction, a confirmation, or an accepted re-reading. */
@Component
class OwnerInvoiceChanges(
    private val repo: Invoices,
    private val edits: InvoiceEdits,
    private val classifier: InvoiceClassifier,
    private val followUps: InvoiceChangeFollowUps,
    private val assetLinks: InvoiceAssetLinks,
    private val review: InvoiceReview,
    private val questions: QuestionService,
    private val alerts: AlertService,
    private val audit: AuditLog,
    private val tx: TransactionTemplate,
) {
    /**
     * The owner's correction. Every changed field becomes OWNER-sourced and the audit keeps each
     * field's before and after. A value NAV reported can be corrected only with a reason, and then
     * the issuer should issue a modifying invoice (a WARNING says so); NAV's original stays visible.
     */
    fun patch(
        id: InvoiceId,
        patch: InvoicePatch,
        actor: String,
        ifMatch: IfMatch,
    ): InvoiceUpdate {
        var partnerChanged = false
        val correction =
            checkNotNull(
                tx.execute {
                    val current = repo.existing(id)
                    ifMatch.check(current.version)
                    edits.corrected(current, patch).also {
                        // A changed date can convert the lines again, without the owner touching them.
                        repo.saveAt(it.invoice, withLines = patch.lines != null || it.invoice.lines != current.lines)
                        assetLinks.settled(current.lines, it.invoice)
                        partnerChanged = classifier.choosePartner(repo.existing(id), patch.partner, actor)
                    }
                },
            )
        // The printed party may have changed: the link follows it, unless the owner chose the partner.
        classifier.relink(id)
        recordCorrection(id, correction, patch.status, actor)
        if (correction.navChanged.isNotEmpty()) {
            alerts.raise(
                code = "NAV_INVOICE_CORRECTED",
                severity = Severity.WARNING,
                text =
                    Catalog.text(
                        "alert.NAV_INVOICE_CORRECTED",
                        "number" to (correction.invoice.invoiceNumber ?: "–"),
                        "fields" to correction.navChanged.map { Catalog.text("field.$it") },
                        "reason" to correction.reason,
                    ),
                dedupeKey = "nav-corrected:$id:${contentKey(correction.changes.toString().toByteArray())}",
                subjectType = "invoice",
                subjectId = id,
            )
        }
        val updated = correction.invoice
        val humanClassified = correction.humanClassified
        if (humanClassified) classifier.rememberTreatment(repo.existing(id), actor)
        if (updated.lines.isNotEmpty() && updated.invoiceNumber != null) questions.cancelOpen("invoice", id, QuestionKind.MANUAL_ENTRY)
        if (!humanClassified && updated.classificationStatus != ClassificationStatus.CONFIRMED) classifier.classify(id)
        val changed =
            correction.changes.isNotEmpty() || patch.status != null || humanClassified || partnerChanged ||
                correction.assetLinksChanged
        val impact = if (changed) followUps.afterChange(id, actor) else emptyList()
        return InvoiceUpdate(repo.existing(id), impact)
    }

    /**
     * The owner confirms the invoice's data. Refused while a BLOCKING check fails, unless
     * [overrideReason] says why it is right anyway (audited with the overridden checks). Claude's
     * reading becomes OWNER_VERIFIED; NAV's and the owner's own entries keep their verification.
     * [ifMatch] is the version the owner saw; null where none is named (the Telegram button).
     */
    fun confirm(
        id: InvoiceId,
        overrideReason: String?,
        via: String,
        actor: String,
        ifMatch: IfMatch?,
    ): InvoiceUpdate {
        val blocking =
            checkNotNull(
                tx.execute {
                    // Without a version to name (the Telegram button) the write must not carry back a
                    // copy read before another write: the row is held from the read until the save.
                    val invoice = if (ifMatch == null) repo.lockedExisting(id) else repo.existing(id)
                    ifMatch?.check(invoice.version)
                    val (confirmed, blocking) = edits.confirmed(invoice, overrideReason, actor)
                    if (ifMatch == null) repo.save(confirmed, withLines = false) else repo.saveAt(confirmed, withLines = false)
                    blocking
                },
            )
        val reason = overrideReason?.trim()?.takeIf { it.isNotEmpty() }
        audit.record(
            actor,
            if (blocking.isEmpty()) AuditAction.INVOICE_CONFIRM else AuditAction.INVOICE_CONFIRM_OVERRIDE,
            "invoice",
            id,
            mapOf(
                "via" to via,
                "overrideReason" to reason,
                "overriddenChecks" to blocking.map { mapOf("field" to it.field, "code" to it.code) },
            ),
        )
        questions.cancelOpen("invoice", id, QuestionKind.MANUAL_ENTRY)
        // A confirmed reading makes a provisional partner a real one.
        classifier.linkAndClassify(id)
        val impact = followUps.afterChange(id, actor)
        return InvoiceUpdate(repo.existing(id), impact)
    }

    /**
     * Takes a new reading's values (a re-extraction the owner accepted): [fields] when given, else
     * every differing field except those the owner typed or NAV reported, which are never
     * overwritten without being named. A NAV value is never replaced from a reading at all: it is
     * corrected with a patch and a reason. The taken fields become CLAUDE-sourced; the invoice stays
     * unverified until it is confirmed. [ifMatch] is the version the owner saw; null for a background
     * reading, which is still written only while the invoice is at the version it read.
     */
    fun applyReading(
        id: InvoiceId,
        reading: InvoiceData,
        fields: List<String>?,
        proposalId: InvoiceProposalId,
        actor: String,
        ifMatch: IfMatch?,
    ): AppliedReading {
        val reread =
            checkNotNull(
                tx.execute {
                    val current = repo.existing(id)
                    ifMatch?.check(current.version)
                    edits.reread(current, reading, fields).also {
                        // A newly read billing kind can convert the lines again, without the lines being taken.
                        repo.saveAt(it.invoice, withLines = InvoiceFields.LINES in it.taken || it.invoice.lines != current.lines)
                        assetLinks.recordLost(id, current.lines, it.invoice.lines)
                    }
                },
            )
        audit.record(
            actor,
            AuditAction.INVOICE_REEXTRACT_ACCEPT,
            "invoice",
            id,
            mapOf(
                "proposalId" to proposalId,
                "changes" to reread.changes,
                "skipped" to reread.skipped,
            ),
        )
        classifier.relink(id)
        if (reread.invoice.classificationStatus != ClassificationStatus.CONFIRMED) classifier.classify(id)
        val impact = if (reread.changes.isNotEmpty()) followUps.afterChange(id, actor) else emptyList()
        val result = repo.existing(id)
        review.announce(result)
        return AppliedReading(result, reread.taken, reread.skipped, impact)
    }

    /**
     * The log entry of a correction. One that changed nothing would be an "Invoice corrected" entry
     * with nothing in it; a partner chosen with it has its own entry (INVOICE_PARTNER_CHANGED).
     */
    private fun recordCorrection(
        id: InvoiceId,
        correction: InvoiceEdits.Correction,
        status: InvoiceStatus?,
        actor: String,
    ) {
        if (correction.changes.isEmpty() && status == null && !correction.humanClassified) return
        audit.record(
            actor,
            AuditAction.INVOICE_PATCH,
            "invoice",
            id,
            mapOf(
                "changes" to correction.changes,
                "reason" to correction.reason,
                "statusChange" to status?.name,
            ),
        )
    }
}
