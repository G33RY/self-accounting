package hu.gergoimre.selfaccounting.app.telegram

import hu.gergoimre.selfaccounting.app.filing.api.FilingButtons
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.inbox.api.ButtonAction
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionService
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceButtons
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceId
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramClient
import hu.gergoimre.selfaccounting.app.telegram.internal.TelegramException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.springframework.web.client.RestClient
import java.util.UUID

class TelegramClientTest {
    @Test
    fun `a failed call reports the error without the bot token from the URL`() {
        val props =
            AppProperties(telegram = AppProperties.Telegram(botToken = "123:SECRET", chatId = "1", apiBaseUrl = "http://127.0.0.1:9"))
        val client = TelegramClient(props, RestClient.builder(), emptyList())

        val error = shouldThrow<TelegramException> { client.sendMessage("x") }

        error.message!! shouldNotContain "SECRET"
    }

    @Test
    fun `button data keeps the formats already sent, round-trips, and rejects anything else`() {
        val filing = FilingId(UUID.fromString("0190a4b2-7c00-7000-8000-000000000001"))
        val question = UUID.fromString("0190a4b2-7c00-7000-8000-000000000002")
        val token = "0123456789abcdef"
        val sent =
            listOf(
                FilingButtons.approve(filing) to "a:0190a4b2-7c00-7000-8000-000000000001",
                FilingButtons.confirmProvisional(filing, token) to "p:0190a4b2-7c00-7000-8000-000000000001:$token",
                ButtonAction(QuestionService.ANSWER_ACTION, question, "1") to "q:0190a4b2-7c00-7000-8000-000000000002:1",
                InvoiceButtons.confirm(InvoiceId(question)) to "i:0190a4b2-7c00-7000-8000-000000000002",
            )

        sent.forEach { (action, data) ->
            action.encoded() shouldBe data
            ButtonAction.parse(data) shouldBe action
            data.toByteArray().size shouldBeLessThanOrEqual 64
        }
        sent.map { it.first.action }.distinct().size shouldBe sent.size
        ButtonAction.parse("a:x") shouldBe null
        ButtonAction.parse("a:42") shouldBe null
        ButtonAction.parse("delete:1") shouldBe null
    }
}
