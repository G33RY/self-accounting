package hu.gergoimre.selfaccounting.app.inbox.internal

import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.common.utc
import hu.gergoimre.selfaccounting.app.platform.generated.jooq.tables.references.NOTIFICATION
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryColumnsRepository
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryDecision
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryTable
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.stereotype.Repository
import tools.jackson.core.type.TypeReference
import java.time.Clock
import java.time.Instant

/** A notification's message: its text and its rows of buttons. */
data class NotificationMessage(
    val text: String,
    val buttons: List<List<Button>>,
)

/** The `notification` rows and their retry columns (docs/spring-platform-adoption.md §5.4). */
@Repository
class NotificationRepository(
    private val dsl: DSLContext,
    private val retries: RetryColumnsRepository,
    private val json: Json,
    private val clock: Clock,
) {
    /**
     * Creates the notification with [dedupeKey], due at once when it goes to Telegram; null when one
     * with this key already exists.
     */
    fun insert(
        dedupeKey: String,
        message: NotificationMessage,
        telegram: Boolean,
    ): NotificationId? {
        val now = clock.instant().utc()
        return dsl
            .insertInto(NOTIFICATION)
            .set(NOTIFICATION.ID, Ids.newId(clock))
            .set(NOTIFICATION.DEDUPE_KEY, dedupeKey)
            .set(NOTIFICATION.CHANNEL, if (telegram) "TELEGRAM" else "WEB")
            .set(NOTIFICATION.TEXT, message.text)
            .set(NOTIFICATION.BUTTONS, JSONB.valueOf(json.write(message.buttons)))
            .set(NOTIFICATION.STATUS, if (telegram) "PENDING" else "WEB_ONLY")
            .set(NOTIFICATION.NEXT_ATTEMPT_AT, if (telegram) now else null)
            .set(NOTIFICATION.CREATED_AT, now)
            .set(NOTIFICATION.UPDATED_AT, now)
            .onConflict(NOTIFICATION.DEDUPE_KEY)
            .doNothing()
            .returning(NOTIFICATION.ID)
            .fetchOne()
            ?.let { NotificationId(checkNotNull(it.id) { "id is null" }) }
    }

    fun message(id: NotificationId): NotificationMessage =
        dsl
            .select(NOTIFICATION.TEXT, NOTIFICATION.BUTTONS)
            .from(NOTIFICATION)
            .where(NOTIFICATION.ID.eq(id.value))
            .fetchSingle { (text, buttons) ->
                NotificationMessage(
                    checkNotNull(text) { "text is null" },
                    json.read(checkNotNull(buttons) { "buttons is null" }.data(), BUTTONS),
                )
            }

    fun markSent(id: NotificationId) {
        dsl
            .update(NOTIFICATION)
            .set(NOTIFICATION.STATUS, "SENT")
            .set(NOTIFICATION.SENT_AT, clock.instant().utc())
            .where(NOTIFICATION.ID.eq(id.value))
            .execute()
    }

    fun markFailed(id: NotificationId) {
        dsl
            .update(NOTIFICATION)
            .set(NOTIFICATION.STATUS, "FAILED")
            .where(NOTIFICATION.ID.eq(id.value))
            .execute()
    }

    /** Claims [id] for a send if it is due; false when it is not due or another attempt holds it. */
    fun claim(
        id: NotificationId,
        now: Instant,
        leaseUntil: Instant,
    ): Boolean = retries.claim(NOTIFICATIONS, id.value, now, leaseUntil)

    /** Claims up to [batch] notifications due again, oldest due first. */
    fun claimDue(
        now: Instant,
        leaseUntil: Instant,
        batch: Int,
    ): List<NotificationId> = retries.claimDue(NOTIFICATIONS, now, leaseUntil, batch).map(::NotificationId)

    fun succeeded(
        id: NotificationId,
        now: Instant,
    ) = retries.succeeded(NOTIFICATIONS, id.value, now)

    fun failed(
        id: NotificationId,
        policy: RetryPolicy,
        error: String?,
        now: Instant,
    ): RetryDecision = retries.failed(NOTIFICATIONS, id.value, policy, error, now)

    private companion object {
        val NOTIFICATIONS = RetryTable(NOTIFICATION)
        val BUTTONS = object : TypeReference<List<List<Button>>>() {}
    }
}
