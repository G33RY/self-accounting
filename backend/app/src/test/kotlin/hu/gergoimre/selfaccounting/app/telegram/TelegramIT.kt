package hu.gergoimre.selfaccounting.app.telegram

import hu.gergoimre.selfaccounting.app.IntegrationTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.currentETag
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.filing.api.FilingKind
import hu.gergoimre.selfaccounting.app.filing.api.FilingService
import hu.gergoimre.selfaccounting.app.filing.api.FilingState
import hu.gergoimre.selfaccounting.app.idempotencyKey
import hu.gergoimre.selfaccounting.app.ifMatch
import hu.gergoimre.selfaccounting.app.inbox.api.NotificationService
import hu.gergoimre.selfaccounting.app.telegram.api.TelegramPoller
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramStateRepository
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import java.time.Duration
import java.time.LocalDate

class TelegramIT : IntegrationTest() {
    @Autowired
    lateinit var bot: TelegramPoller

    @Autowired
    lateinit var filings: FilingService

    @Autowired
    lateinit var state: TelegramStateRepository

    @Autowired
    lateinit var notifications: NotificationService

    private val november = LocalDate.parse("2026-11-01")

    /** These tests read the Hungarian texts: the owner chose Hungarian before the profile made the filings. */
    @BeforeEach
    fun profile() {
        fake.calls.clear()
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"language":"hu"}"""
            }.andExpect { status { isOk() } }
        settle()
        mockMvc.put("/api/v1/profile") {
            contentType = MediaType.APPLICATION_JSON
            content = TestProfiles.json()
        }
        settle()
    }

    private fun novemberFiling() = filings.list(FilingKind.VAT_RETURN, false).first { it.periodStart == november }

    @Test
    fun `each new filing is sent once for approval with the amount, deadline, account and a button`() {
        val filing = novemberFiling()
        val message = fake.sent("sendMessage").single { it.contains("2026. november 1.") }

        message shouldContain "Határidő: 2026. december 21."
        message shouldContain "Közlemény: 8123456789"
        message shouldContain "\"callback_data\":\"a:${filing.id}\""
        message shouldContain "\"chat_id\":\"4242\""

        filings.refreshAll()
        fake.sent("sendMessage").count { it.contains("2026. november 1.") } shouldBe 1
    }

    @Test
    fun `Telegram speaks English until the owner chooses Hungarian`() {
        mockMvc
            .put("/api/v1/settings") {
                ifMatch(mockMvc.currentETag("/api/v1/settings"))
                contentType = MediaType.APPLICATION_JSON
                content = """{"language":"en"}"""
            }.andExpect { status { isOk() } }
        settle()
        val filing = novemberFiling()

        fake.queueCallback(150, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()

        fake.sent("answerCallbackQuery").single() shouldContain "Approved: VAT return (form 2665) 1 November 2026 – 30 November 2026"
    }

    @Test
    fun `an approval button pressed in another chat is ignored, in the owner's chat it approves`() {
        val filing = novemberFiling()

        fake.queueCallback(100, chatId = 9999, data = "a:${filing.id}")
        bot.pollOnce()
        filings.get(filing.id).state shouldBe FilingState.AWAITING_APPROVAL
        fake.sent("answerCallbackQuery").size shouldBe 0
        state.updateOffset() shouldBe 101L

        fake.queueCallback(101, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()
        filings.get(filing.id).state shouldBe FilingState.APPROVED
        filings.get(filing.id).approvedVia shouldBe "TELEGRAM"
        fake.sent("answerCallbackQuery").single() shouldContain "Jóváhagyva"
        fake.sent("getUpdates").last() shouldContain "\"offset\":101"
    }

    @Test
    fun `a button press delivered again after a crash before its offset was stored approves once`() {
        val filing = novemberFiling()
        fake.queueCallback(300, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()
        filings.get(filing.id).state shouldBe FilingState.APPROVED

        // The crash lost the offset commit: Telegram delivers the same update again.
        state.setUpdateOffset(300)
        fake.queueCallback(300, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()

        filings.get(filing.id).state shouldBe FilingState.APPROVED
        count("audit_log", "subject_id = '${filing.id}' and action = 'FILING_APPROVED'") shouldBe 1
        state.updateOffset() shouldBe 301L
    }

    @Test
    fun `(j) an approval from the chat is recorded as the chat, in the same actor format as the web`() {
        val filing = novemberFiling()
        fake.queueCallback(310, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()

        jdbc
            .sql("select actor from audit_log where action = 'FILING_APPROVED' and subject_id = :id")
            .param("id", filing.id.value)
            .query(String::class.java)
            .single() shouldBe "telegram:4242"
    }

    @Test
    fun `a message Telegram does not take is retried at the policy's times, then marked failed`() {
        fake.failSends = true
        try {
            notifications.notify("test-retry", "hello") shouldBe true
            count("notification", "status = 'PENDING' and attempts = 1") shouldBe 1

            // Policy `notification`: 5 attempts, 1 min doubling to 30 min.
            for (wait in listOf(1L, 2L, 4L, 8L)) {
                clock.advance(Duration.ofMinutes(wait).minusSeconds(1))
                notifications.retryDue() shouldBe 0
                clock.advance(Duration.ofSeconds(1))
                notifications.retryDue() shouldBe 1
            }

            count("notification", "status = 'FAILED' and attempts = 5 and next_attempt_at is null") shouldBe 1
            fake.sent("sendMessage").count { it.contains("hello") } shouldBe 5
            clock.advance(Duration.ofDays(1))
            notifications.retryDue() shouldBe 0
        } finally {
            fake.failSends = false
        }
    }

    private fun makeProvisional(id: FilingId) {
        jdbc
            .sql(
                "update filing set provisional_inputs = " +
                    """'["minimumWage (Example agreement 2026-11-19, https://example.org/wage)"]'::jsonb where id = :id""",
            ).param("id", id.value)
            .update()
    }

    private fun confirmationPath(id: FilingId): String =
        jdbc
            .sql("select details->>'confirmationPath' from audit_log where action = 'FILING_APPROVED' and subject_id = :id")
            .param("id", id.value)
            .query(String::class.java)
            .single()

    @Test
    fun `a provisional filing needs the second button, which alone approves it and is logged as that path`() {
        val filing = novemberFiling()
        makeProvisional(filing.id)

        fake.queueCallback(200, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()
        filings.get(filing.id).state shouldBe FilingState.AWAITING_APPROVAL
        fake.sent("answerCallbackQuery").single() shouldContain "Még egy megerősítés kell"
        val second = fake.sent("sendMessage").last()
        second shouldContain "Előzetes adatokkal is jóváhagyom"
        second shouldContain "• minimálbér"
        second shouldNotContain "Example agreement"
        val callback = Regex("\"callback_data\":\"(p:${filing.id}:[0-9a-f]{16})\"").find(second)!!.groupValues[1]

        fake.queueCallback(201, chatId = 4242, data = callback)
        bot.pollOnce()
        filings.get(filing.id).state shouldBe FilingState.APPROVED
        filings.get(filing.id).approvedVia shouldBe "TELEGRAM"
        confirmationPath(filing.id) shouldBe "TELEGRAM_SECOND_BUTTON"

        // The token is single-use.
        jdbc.sql("update filing set state = 'AWAITING_APPROVAL' where id = :id").param("id", filing.id.value).update()
        fake.queueCallback(202, chatId = 4242, data = callback)
        bot.pollOnce()
        filings.get(filing.id).state shouldBe FilingState.AWAITING_APPROVAL
        fake.sent("answerCallbackQuery").last() shouldContain "lejárt vagy már felhasználták"
    }

    @Test
    fun `the second button expires after 10 minutes`() {
        val filing = novemberFiling()
        makeProvisional(filing.id)
        fake.queueCallback(300, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()
        val callback = Regex("\"callback_data\":\"(p:${filing.id}:[0-9a-f]{16})\"").find(fake.sent("sendMessage").last())!!.groupValues[1]
        jdbc
            .sql("select (extract(epoch from expires_at) - :now)::bigint from telegram_confirmation")
            .param("now", IntegrationTest.TODAY.toEpochSecond())
            .query(Long::class.java)
            .single() shouldBe 600L

        // Clock at TODAY: the token is as old as its whole lifetime.
        jdbc.sql("update telegram_confirmation set expires_at = :at").param("at", IntegrationTest.TODAY.toOffsetDateTime()).update()
        fake.queueCallback(301, chatId = 4242, data = callback)
        bot.pollOnce()
        filings.get(filing.id).state shouldBe FilingState.AWAITING_APPROVAL
        fake.sent("answerCallbackQuery").last() shouldContain "lejárt"
    }

    @Test
    fun `on the web a provisional filing still needs the typed confirmation, logged as TYPED`() {
        val filing = novemberFiling()
        makeProvisional(filing.id)

        mockMvc
            .post("/api/v1/filings/${filing.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))
            }.andExpect { status { isBadRequest() } }
        mockMvc
            .post("/api/v1/filings/${filing.id}/approve") {
                idempotencyKey()
                ifMatch(mockMvc.currentETag("/api/v1/filings/${filing.id}"))
                contentType = MediaType.APPLICATION_JSON
                content =
                    """{"confirmation":"${hu.gergoimre.selfaccounting.app.platform.i18n.Catalog.render(
                        "filing.provisionalConfirmation",
                        emptyMap(),
                        hu.gergoimre.selfaccounting.app.platform.i18n.Language.EN,
                    )}"}"""
            }.andExpect { status { isOk() } }

        confirmationPath(filing.id) shouldBe "TYPED"
    }

    @Test
    fun `a filing without provisional inputs is approved by the first button, logged as NONE`() {
        val filing = novemberFiling()
        fake.queueCallback(400, chatId = 4242, data = "a:${filing.id}")
        bot.pollOnce()
        confirmationPath(filing.id) shouldBe "NONE"
    }

    companion object {
        val fake = FakeTelegram()

        @JvmStatic
        @DynamicPropertySource
        fun telegram(registry: DynamicPropertyRegistry) {
            registry.add("app.telegram.bot-token") { "123:SECRET" }
            registry.add("app.telegram.chat-id") { "4242" }
            registry.add("app.telegram.api-base-url") { fake.url }
        }
    }
}
