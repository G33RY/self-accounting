package hu.gergoimre.selfaccounting.app.platform.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.filing.internal.FilingJobs
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.platform.jobs.RunOutcome
import hu.gergoimre.selfaccounting.app.profile.profileETag
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.awaitility.Awaitility
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** The event publication registry and its maintenance jobs (docs/spring-platform-adoption.md §2.3, plan §10 step 7). */
@Import(EventPublicationsIT.Listener::class)
class EventPublicationsIT : IntegrationTest() {
    @Autowired
    lateinit var events: DomainEvents

    @Autowired
    lateinit var tx: TransactionTemplate

    @Autowired
    lateinit var publications: EventPublications

    @BeforeEach
    fun reset() {
        failures.set(0)
        delivered.set(0)
        // Every job's row exists from now, as in the running app, so the 5-minute sweep is due 5 minutes on.
        dispatcher.expireClaims()
    }

    private fun publish(note: String = "x") =
        tx.executeWithoutResult {
            events.publish { stamp -> Pinged(note, stamp.eventId, stamp.occurredAt) }
        }

    private fun awaitFailed() {
        Awaitility.await().atMost(Duration.ofSeconds(10)).until { count("event_publication", "status = 'FAILED'") == 1 }
    }

    @Test
    fun `a listener's work happens after the publisher's commit, once`() {
        publish()

        awaitListeners()
        delivered.get() shouldBe 1
        count("event_publication") shouldBe 0
        count("event_publication_archive", "completion_date is not null") shouldBe 1
    }

    @Test
    fun `a listener that throws leaves its publication incomplete, and the resubmit job delivers it once it is over 5 minutes old, once`() {
        failures.set(1)
        publish()
        awaitFailed()
        delivered.get() shouldBe 0

        clock.advance(Duration.ofMinutes(4))
        tick()[EventPublicationJobs.RESUBMIT] shouldBe null
        // Older than 5 minutes: Modulith's minimum age is exclusive.
        clock.advance(Duration.ofMinutes(1).plusSeconds(1))
        tick()[EventPublicationJobs.RESUBMIT] shouldBe RunOutcome.SUCCEEDED

        awaitListeners()
        delivered.get() shouldBe 1
        clock.advance(Duration.ofMinutes(5))
        tick()
        delivered.get() shouldBe 1
    }

    @Test
    fun `at the next start what the previous process left undelivered is delivered, whatever its age`() {
        failures.set(1)
        publish()
        awaitFailed()

        // What StartupJobs does when the serving app starts, a moment later.
        clock.advance(Duration.ofSeconds(1))
        publications.resubmitOutstanding()

        awaitListeners()
        delivered.get() shouldBe 1
    }

    @Test
    fun `a publication still undelivered after an hour raises one alert`() {
        failures.set(Int.MAX_VALUE)
        publish()
        awaitFailed()

        clock.advance(Duration.ofMinutes(59))
        tick()
        count("alert", "code = 'EVENT_UNDELIVERED'") shouldBe 0
        clock.advance(Duration.ofMinutes(6))
        tick()
        count("alert", "code = 'EVENT_UNDELIVERED'") shouldBe 1
        clock.advance(Duration.ofMinutes(5))
        tick()
        count("alert", "code = 'EVENT_UNDELIVERED'") shouldBe 1
    }

    @Test
    fun `a publisher whose transaction rolls back delivers nothing`() {
        shouldThrow<IllegalStateException> {
            tx.executeWithoutResult {
                events.publish { stamp -> Pinged("rolled back", stamp.eventId, stamp.occurredAt) }
                error("the change failed")
            }
        }

        count("event_publication") shouldBe 0
        delivered.get() shouldBe 0
    }

    @Test
    fun `an event published outside a transaction is refused, not lost`() {
        shouldThrow<IllegalStateException> { events.publish { stamp -> Pinged("no transaction", stamp.eventId, stamp.occurredAt) } }
    }

    @Test
    fun `ten profile saves in a minute cause one filings refresh carrying every cause`() {
        repeat(10) { i ->
            clock.advance(Duration.ofSeconds(5))
            mockMvc
                .put("/api/v1/profile") {
                    mockMvc.profileETag()?.let { ifMatch(it) }
                    contentType = MediaType.APPLICATION_JSON
                    content = TestProfiles.json(reason = "edit $i")
                }.andExpect { status { isOk() } }
        }
        awaitListeners()
        jdbc
            .sql("select jsonb_array_length(request_causes) from scheduled_job where name = :job")
            .param("job", FilingJobs.FILINGS_REFRESH)
            .query(Int::class.java)
            .single() shouldBe 10

        settle()[FilingJobs.FILINGS_REFRESH] shouldBe RunOutcome.SUCCEEDED
        count("job_run", "job = '${FilingJobs.FILINGS_REFRESH}'") shouldBe 1
    }

    /** A test event; the listener fails as often as [failures] says. */
    data class Pinged(
        val note: String,
        override val eventId: UUID,
        override val occurredAt: Instant,
        override val version: Int = 1,
    ) : DomainEvent

    @TestConfiguration
    class Listener {
        @ApplicationModuleListener
        fun on(event: Pinged) {
            check(failures.getAndDecrement() <= 0) { "listener failure for ${event.note}" }
            delivered.incrementAndGet()
        }
    }

    companion object {
        val failures = AtomicInteger()
        val delivered = AtomicInteger()
    }
}
