package hu.gergoimre.selfaccounting.app.audit.api

import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.selfaccounting.app.audit.internal.AuditEntryId
import hu.gergoimre.selfaccounting.app.audit.internal.AuditLabels
import hu.gergoimre.selfaccounting.app.audit.internal.AuditLogRepository
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.uuid
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.core.Text
import io.swagger.v3.oas.annotations.media.Schema
import org.springframework.stereotype.Service
import java.time.OffsetDateTime
import java.util.UUID

data class AuditEntry(
    val id: AuditEntryId,
    val at: OffsetDateTime,
    val actor: String,
    @field:Schema(description = "The stored action code; show actionLabel") val action: String,
    val subjectType: String?,
    val subjectId: UUID?,
    @field:Schema(
        description = "The stored details as JSON, for the invoice history's before and after values; show detailLines",
    ) val details: String,
    @field:Schema(description = "Who acted, in words") val actorLabel: Text,
    @field:Schema(description = "What happened, in words") val actionLabel: Text,
    @field:Schema(
        description = "What it happened to, named as the owner knows it (an invoice by number and partner); null without a subject",
    )
    val subjectLabel: Text?,
    @field:Schema(description = "The details, one sentence each, with other subjects named instead of their ids") val detailLines:
        List<AuditDetailLine>,
)

/** One detail in words; a detail naming another subject links to it. */
data class AuditDetailLine(
    val text: Text,
    @field:Schema(description = "The stored detail this line shows (e.g. reason), as in details")
    val detail: String,
    @field:Schema(description = "The subject this detail names, to open it; null when it names none or it no longer exists")
    val link: AuditLink? = null,
)

/** A subject to open: its type (`invoice`, `document`, `partner`, `filing`, …) and id. */
data class AuditLink(
    val type: String,
    val id: UUID,
)

/** Append-only record of approvals, submissions, profile changes, imports and other decisions. */
@Service
class AuditLog(
    private val entries: AuditLogRepository,
    private val labels: AuditLabels,
    private val json: Json,
) {
    fun record(
        actor: String,
        action: AuditAction,
        subjectType: String? = null,
        subjectId: Identifier? = null,
        details: Map<String, Any?> = emptyMap(),
    ) {
        entries.insert(actor, action.name, subjectType, subjectId.uuid, json.write(details))
    }

    companion object {
        /** [text] as a detail: its catalog key and params, so the log shows it in the reader's language. */
        fun text(text: Text): Map<String, Any> = mapOf("key" to text.key, "params" to text.params)
    }

    /** One page of the entries, newest first, in words. */
    fun page(
        cursor: String?,
        size: Int,
    ): PageResponse<AuditEntry> {
        val rows = entries.page(cursor, size)
        return PageResponse(labels.entries(rows.items), rows.nextCursor)
    }

    /** The newest [limit] entries about one subject, newest first, in words: a page's change history. */
    fun ofSubject(
        subjectType: String,
        subjectId: Identifier,
        limit: Int,
    ): List<AuditEntry> = labels.entries(entries.ofSubject(subjectType, subjectId.value, limit))
}
