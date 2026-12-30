package hu.gergoimre.selfaccounting.app.telegram

import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.platform.jobs.RetryPolicies
import hu.gergoimre.selfaccounting.app.telegram.api.TelegramPoller
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramClient
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramException
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramStateRepository
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.after
import org.mockito.Mockito.mock
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** The poller's backoff and shutdown (docs/spring-platform-adoption.md §5.6), without Spring or Telegram. */
class TelegramPollerBackoffTest {
    private val telegram = mock(TelegramClient::class.java)
    private var poller: TelegramPoller? = null

    private fun poller(retry: Map<String, AppProperties.Retry> = emptyMap()): TelegramPoller {
        val props = AppProperties(retry = retry)
        return TelegramPoller(
            telegram = telegram,
            props = props,
            state = mock(TelegramStateRepository::class.java),
            updates = mock(),
            alerts = mock(),
            clock = Clock.fixed(Instant.parse("2026-12-27T09:00:00Z"), ZoneId.of("Europe/Budapest")),
            tx = mock(),
            policies = RetryPolicies(props),
        ).also { poller = it }
    }

    @AfterEach
    fun stop() {
        poller?.stop()
    }

    @Test
    fun `by default a failing poll waits 1 s, doubling up to a minute`() {
        val delays = (1..8).map { poller().backoff().delay(it).seconds }

        delays shouldBe listOf(1L, 2L, 4L, 8L, 16L, 32L, 60L, 60L)
        poller().backoff().maxAttempts shouldBe Int.MAX_VALUE
    }

    @Test
    fun `a failed poll is not retried before its backoff, and stop() ends the wait within a second`() {
        `when`(telegram.enabled).thenReturn(true)
        `when`(telegram.getUpdates(ArgumentMatchers.any())).thenThrow(TelegramException("Bad Gateway"))
        val poller = poller(mapOf("telegram-poll" to AppProperties.Retry(firstDelay = Duration.ofHours(1))))

        poller.start()
        verify(telegram, timeout(5_000).times(1)).getUpdates(ArgumentMatchers.any())
        // Waiting out the hour: no second poll in the meantime.
        verify(telegram, after(300).times(1)).getUpdates(ArgumentMatchers.any())

        poller.stop()

        poller.awaitTermination(Duration.ofSeconds(1)) shouldBe true
        poller.isRunning shouldBe false
    }

    @Test
    fun `a poller that never started stops at once`() {
        val poller = poller()

        poller.stop()

        poller.awaitTermination(Duration.ofMillis(10)) shouldBe true
    }
}
