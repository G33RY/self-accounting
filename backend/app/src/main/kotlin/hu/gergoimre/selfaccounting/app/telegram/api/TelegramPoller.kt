package hu.gergoimre.selfaccounting.app.telegram.api

import hu.gergoimre.selfaccounting.app.inbox.api.AlertService
import hu.gergoimre.selfaccounting.app.inbox.api.Severity
import hu.gergoimre.selfaccounting.app.platform.common.isolatingFailure
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicies
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicy
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramClient
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramStateRepository
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramUpdateHandler
import org.slf4j.LoggerFactory
import org.springframework.context.SmartLifecycle
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Long-polls Telegram for button presses and commands, on the app's one hand-made thread
 * (docs/spring-platform-adoption.md §5.1, §5.6), and hands each to [TelegramUpdateHandler]. Each
 * update is handled and its offset stored in one
 * transaction, so a crash re-delivers at most the update in progress, and handling is idempotent.
 * A failing poll backs off by the `telegram-poll` policy; failing for 15 minutes raises an alert.
 */
@Component
class TelegramPoller(
    private val telegram: TelegramClient,
    private val props: AppProperties,
    private val state: TelegramStateRepository,
    private val updates: TelegramUpdateHandler,
    private val alerts: AlertService,
    private val clock: Clock,
    private val tx: TransactionTemplate,
    private val policies: RetryPolicies,
) : SmartLifecycle {
    private val log = LoggerFactory.getLogger(javaClass)
    private val lastPoll = AtomicReference<Instant?>(null)
    private val startedAt = AtomicReference<Instant?>(null)

    @Volatile
    private var running = false
    private var thread: Thread? = null

    /** Counted down by [stop]: the backoff waits on it, so stopping never waits out a delay. */
    @Volatile
    private var stopped = CountDownLatch(0)

    /**
     * Alive when the last long poll returned within the poll timeout plus a minute; right after
     * start, before the first poll could have returned, it counts as alive.
     */
    val alive: Boolean
        get() {
            val grace = props.telegram.pollTimeout.plusMinutes(1)
            val now = Instant.now(clock)
            val last = lastPoll.get() ?: return startedAt.get()?.let { Duration.between(it, now) < grace } ?: false
            return Duration.between(last, now) < grace
        }

    val lastPollAt: Instant? get() = lastPoll.get()

    override fun start() {
        // A lifecycle bean other beans use, so not @ServingOnly: it stays idle in the migrate-only run.
        if (!telegram.enabled || !props.scheduling.enabled || props.migrateOnly) return
        running = true
        stopped = CountDownLatch(1)
        startedAt.set(Instant.now(clock))
        thread = Thread.ofVirtual().name("telegram-poller").start(::loop)
    }

    override fun stop() {
        running = false
        stopped.countDown()
        thread?.interrupt()
    }

    override fun isRunning(): Boolean = running

    /** Waits up to [timeout] for the poll thread to end after [stop]; true when it has (or never ran). */
    internal fun awaitTermination(timeout: Duration): Boolean = thread?.join(timeout) ?: true

    private fun loop() {
        var failures = 0
        var failingSince: Instant? = null
        while (running) {
            // A failed poll (network, Telegram, database) must not end the poller; it retries with backoff.
            isolatingFailure { pollOnce() }
                .onSuccess {
                    failures = 0
                    failingSince = null
                }.onFailure { e ->
                    failures++
                    val since = failingSince ?: Instant.now(clock).also { failingSince = it }
                    val delay = backoff().delay(failures)
                    log.warn("Telegram poll failed, retrying in {}: {}", delay, e.message)
                    reportIfFailingLong(since)
                    if (!awaitStop(delay)) return
                }
        }
    }

    /** The backoff between failed polls: unlimited attempts, 1 s doubling to 1 min unless configured. */
    fun backoff(): RetryPolicy = policies.forName(POLICY_NAME, POLICY)

    /** Waits [delay] unless the poller is stopped first; false when it was stopped. */
    fun awaitStop(delay: Duration): Boolean =
        try {
            !stopped.await(delay.toMillis(), TimeUnit.MILLISECONDS) && running
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

    private fun reportIfFailingLong(since: Instant) {
        if (Duration.between(since, Instant.now(clock)) < FAILING_ALERT_AFTER) return
        alerts.raise(
            code = "TELEGRAM_POLL_FAILING",
            severity = Severity.WARNING,
            text = Catalog.text("alert.TELEGRAM_POLL_FAILING", "minutes" to FAILING_ALERT_AFTER.toMinutes()),
            dedupeKey = "telegram-poll-failing:${LocalDate.now(clock)}",
        )
    }

    fun pollOnce() {
        val offset = state.updateOffset()
        val received = telegram.getUpdates(offset)
        lastPoll.set(Instant.now(clock))
        for (update in received) {
            isolatingFailure {
                tx.executeWithoutResult {
                    updates.handle(update)
                    state.setUpdateOffset(update.updateId + 1)
                }
            }.onFailure { e ->
                // An update that cannot be handled is skipped, or it would block every later button press.
                log.warn("Telegram update {} could not be handled and is skipped", update.updateId, e)
                state.setUpdateOffset(update.updateId + 1)
            }
        }
    }

    private companion object {
        const val POLICY_NAME = "telegram-poll"
        val POLICY = RetryPolicy(Int.MAX_VALUE, Duration.ofSeconds(1), Duration.ofMinutes(1))
        val FAILING_ALERT_AFTER: Duration = Duration.ofMinutes(15)
    }
}
