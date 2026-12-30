package hu.gergoimre.selfaccounting.app.inbox.api

import hu.gergoimre.selfaccounting.app.inbox.internal.NotificationMessage
import hu.gergoimre.selfaccounting.app.inbox.internal.NotificationRepository
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicies
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration

/**
 * Sends a message to the owner at most once per [dedupe key][notify]. Telegram when configured;
 * the web dashboard always shows the alerts and questions behind it, so it is the fallback channel.
 * A Telegram send is retried work (docs/spring-platform-adoption.md §5.4): tried at once, then by
 * the `notification-retry` sweep at the `notification` policy's times, and FAILED after the last.
 */
@Service
class NotificationService(
    private val notifications: NotificationRepository,
    private val delivery: NotificationChannel,
    private val policies: RetryPolicies,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Returns false when a notification with this key was already created (nothing is sent again). */
    fun notify(
        dedupeKey: String,
        text: String,
        buttons: List<List<Button>> = emptyList(),
    ): Boolean {
        val message = NotificationMessage(text, buttons)
        val id = notifications.insert(dedupeKey, message, delivery.enabled) ?: return false
        if (delivery.enabled && notifications.claim(id, clock.instant(), clock.instant().plus(SEND_LEASE))) {
            send(id, message)
        }
        return true
    }

    /** The sweep: every notification due again; returns how many were tried. */
    fun retryDue(): Int {
        if (!delivery.enabled) return 0
        val now = clock.instant()
        val due = notifications.claimDue(now, now.plus(SEND_LEASE), BATCH)
        due.forEach { id -> send(id, notifications.message(id)) }
        return due.size
    }

    private fun send(
        id: NotificationId,
        message: NotificationMessage,
    ) {
        try {
            delivery.send(message.text, message.buttons)
            notifications.succeeded(id, clock.instant())
            notifications.markSent(id)
        } catch (e: NotificationNotDelivered) {
            log.warn("Notification {} not delivered: {}", id, e.message)
            val policy = policies.forName(POLICY_NAME, POLICY)
            if (notifications.failed(id, policy, e.message, clock.instant()) == RetryDecision.GiveUp) {
                // Telegram is the channel that failed: the web inbox still shows the alert or question behind it.
                notifications.markFailed(id)
            }
        }
    }

    companion object {
        const val JOB = "notification-retry"
        private const val POLICY_NAME = "notification"
        private val POLICY = RetryPolicy(5, Duration.ofMinutes(1), Duration.ofMinutes(30))
        private val SEND_LEASE = Duration.ofMinutes(2)
        private const val BATCH = 50
    }
}
