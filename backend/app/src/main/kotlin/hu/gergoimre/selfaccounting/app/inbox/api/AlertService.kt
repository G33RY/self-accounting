package hu.gergoimre.selfaccounting.app.inbox.api

import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.selfaccounting.app.audit.api.AuditAction
import hu.gergoimre.selfaccounting.app.audit.api.AuditLog
import hu.gergoimre.selfaccounting.app.inbox.internal.AlertRepository
import hu.gergoimre.selfaccounting.app.platform.alerts.OperationalAlerts
import hu.gergoimre.selfaccounting.app.platform.common.Actor
import hu.gergoimre.selfaccounting.app.platform.common.exception
import hu.gergoimre.selfaccounting.app.platform.common.uuid
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.app.platform.web.PageResponse
import hu.gergoimre.selfaccounting.core.Text
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.OffsetDateTime
import java.util.UUID

enum class Severity { INFO, WARNING, CRITICAL }

/** An alert to raise: [AlertService.raise]'s arguments, for [AlertService.follow]. */
data class AlertDraft(
    val code: String,
    val severity: Severity,
    val text: Text,
    val dedupeKey: String,
    val subjectType: String? = null,
    val subjectId: Identifier? = null,
    val details: List<Text> = emptyList(),
)

data class Alert(
    val id: AlertId,
    val code: String,
    val severity: Severity,
    val text: Text,
    val details: List<Text>,
    val subjectType: String?,
    val subjectId: UUID?,
    val createdAt: OffsetDateTime,
    val ackedAt: OffsetDateTime?,
    val ackedBy: String?,
)

/**
 * Something the owner must know about. WARNING and CRITICAL alerts also go to Telegram; INFO stays
 * in the web inbox. Raising is idempotent per dedupe key: a daily job that keeps
 * finding the same problem raises one alert, and the key decides when a repeat is a new alert
 * (include the date or period in it). An alert about a state that changes uses [follow] instead.
 */
@Service
class AlertService(
    private val alerts: AlertRepository,
    private val notifications: NotificationService,
    private val audit: AuditLog,
    private val messages: Messages,
    private val props: AppProperties,
    private val tx: TransactionTemplate,
) : OperationalAlerts {
    override fun warn(
        code: String,
        text: Text,
        dedupeKey: String,
    ) {
        raise(code, Severity.WARNING, text, dedupeKey)
    }

    /** Returns the new alert, or null when one with [dedupeKey] already exists. */
    fun raise(
        code: String,
        severity: Severity,
        text: Text,
        dedupeKey: String,
        subjectType: String? = null,
        subjectId: Identifier? = null,
        details: List<Text> = emptyList(),
    ): Alert? {
        val alert = alerts.insert(code, severity, text, dedupeKey, subjectType, subjectId.uuid, details) ?: return null
        tell(alert)
        return alert
    }

    /** Sends a new [alert] to Telegram; INFO is for the web inbox only, Telegram is kept for what needs the owner's attention. */
    private fun tell(alert: Alert) {
        val icon =
            when (alert.severity) {
                Severity.CRITICAL -> "🚨"
                Severity.WARNING -> "⚠️"
                Severity.INFO -> return
            }
        val body =
            (
                listOf(
                    "$icon ${messages.forOwner(alert.text)}",
                ) + alert.details.map { "• ${messages.forOwner(it)}" }
            ).joinToString("\n")
        notifications.notify("alert:${alert.id}", "$body\n${props.publicUrl.trimEnd('/')}/alerts")
    }

    /**
     * Keeps the one open alert of [topic], the start of its dedupe keys, in step with a state that
     * lasts and changes rather than an event: the reserve, the items waiting for a category, a shadow
     * return's differences. This is the one place that decides between rewording, replacing and
     * closing such an alert:
     * - [state] null: the open alert is closed;
     * - the same dedupe key, or a change [isNews] calls no news (given the open alert's text) at no
     *   higher severity: the open alert is reworded in place, and nobody is told again;
     * - news: the open alert is closed and [state] raised as a new one, on Telegram as with [raise].
     *
     * A situation the owner acknowledged (its dedupe key) stays quiet. Returns the new alert, if any.
     */
    fun follow(
        topic: String,
        state: AlertDraft?,
        isNews: (open: Text) -> Boolean = { true },
    ): Alert? {
        require(state == null || state.dedupeKey.startsWith(topic)) { "The dedupe key ${state?.dedupeKey} is not of $topic" }
        val raised =
            tx.execute {
                val open = alerts.open(topic)
                val kept =
                    state
                        ?.let { s ->
                            open.firstOrNull { it.dedupeKey == s.dedupeKey }
                                ?: open.lastOrNull()?.takeUnless { s.severity > it.severity || isNews(it.text) }
                        }?.takeUnless { alerts.keyTaken(checkNotNull(state).dedupeKey, it.id) }
                if (state != null && kept != null) alerts.reword(kept.id, state.severity, state.text, state.details, state.dedupeKey)
                alerts.retire(open.map { it.id } - setOfNotNull(kept?.id), Actor.SYSTEM).forEach(::recordObsolete)
                if (state == null || kept != null) {
                    null
                } else {
                    alerts.insert(
                        state.code,
                        state.severity,
                        state.text,
                        state.dedupeKey,
                        state.subjectType,
                        state.subjectId.uuid,
                        state.details,
                    )
                }
            }
        raised?.let(::tell)
        return raised
    }

    /** The newest 500 alerts, newest first, for the dashboard and Telegram. */
    fun list(includeAcked: Boolean): List<Alert> = alerts.list(includeAcked)

    /** One page of the alerts, newest first; the acknowledged ones only when [includeAcked]. */
    fun page(
        includeAcked: Boolean,
        cursor: String?,
        size: Int,
    ): PageResponse<Alert> = alerts.page(includeAcked, cursor, size)

    fun ack(
        id: AlertId,
        actor: String,
    ): Alert {
        val alert = alerts.ack(id, actor) ?: throw InboxError.ALERT_NOT_FOUND.exception("id" to id)
        audit.record(actor, AuditAction.ALERT_ACK, "alert", id)
        return alert
    }

    /** Acknowledges the open alerts about [subjectType] [subjectId] (or with [dedupeKey]) once they no longer apply. */
    fun ackObsolete(
        actor: String,
        subjectType: String? = null,
        subjectId: Identifier? = null,
        dedupeKey: String? = null,
    ): Int {
        val ids = alerts.ackOpen(actor, subjectType, subjectId.uuid, dedupeKey)
        ids.forEach { recordObsolete(it, actor) }
        return ids.size
    }

    /**
     * Closes the open alerts of [topic], the start of their dedupe keys, whose cause [isGone] says has
     * ended: for alerts raised once per event, such as a deadline reminder once the return is filed.
     * The dedupe key is freed, so the alert can come again if its cause does. Returns how many closed.
     */
    fun retireGone(
        topic: String,
        isGone: (dedupeKey: String) -> Boolean,
    ): Int =
        tx.execute {
            val gone = alerts.open(topic).filter { isGone(it.dedupeKey) }.map { it.id }
            alerts.retire(gone, Actor.SYSTEM).onEach(::recordObsolete).size
        }

    private fun recordObsolete(
        id: AlertId,
        actor: String = Actor.SYSTEM,
    ) {
        audit.record(actor, AuditAction.ALERT_ACK, "alert", id, mapOf("reason" to "obsolete"))
    }

    /** The dedupe keys of every alert ever raised with [code], acknowledged or not. */
    fun dedupeKeys(code: String): List<String> = alerts.dedupeKeys(code)
}
