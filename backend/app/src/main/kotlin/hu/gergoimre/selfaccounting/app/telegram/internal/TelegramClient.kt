package hu.gergoimre.selfaccounting.app.telegram.internal

import hu.gergoimre.selfaccounting.app.inbox.api.Button
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.boot.restclient.RestClientCustomizer
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.util.UriUtils
import tools.jackson.databind.JsonNode
import java.net.http.HttpClient
import java.time.Duration

/** One update from getUpdates, reduced to what the bot handles. */
data class TelegramUpdate(
    val updateId: Long,
    val chatId: String?,
    val text: String?,
    val callbackQueryId: String?,
    val callbackData: String?,
)

/** Failure talking to Telegram. The message never contains the bot token (it is part of the URL). */
class TelegramException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Minimal Bot API client over HTTPS (outbound only, long polling; no webhook, so no open port).
 * Every call has a timeout; getUpdates waits up to the long-poll timeout plus a margin.
 */
@Component
class TelegramClient(
    private val props: AppProperties,
    builder: RestClient.Builder,
    customizers: List<RestClientCustomizer>,
) {
    private val config = props.telegram
    val enabled: Boolean get() = config.enabled

    private val client: RestClient =
        run {
            val http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build()
            val factory = JdkClientHttpRequestFactory(http).apply { setReadTimeout(config.pollTimeout.plus(READ_MARGIN)) }
            customizers.forEach { it.customize(builder) }
            builder.requestFactory(factory).baseUrl(config.apiBaseUrl.trimEnd('/')).build()
        }

    fun sendMessage(
        text: String,
        buttons: List<List<Button>> = emptyList(),
    ): Long {
        val body =
            buildMap<String, Any> {
                put("chat_id", config.chatId)
                put("text", text)
                put("disable_web_page_preview", true)
                if (buttons.isNotEmpty()) {
                    put("reply_markup", mapOf("inline_keyboard" to buttons.map { row -> row.map(::inlineButton) }))
                }
            }
        return call("sendMessage", body).path("result").path("message_id").asLong()
    }

    private fun inlineButton(button: Button): Map<String, String> =
        button.url?.let { mapOf("text" to button.text, "url" to it) }
            ?: mapOf("text" to button.text, "callback_data" to checkNotNull(button.callbackData))

    fun answerCallbackQuery(
        callbackQueryId: String,
        text: String,
    ) {
        call("answerCallbackQuery", mapOf("callback_query_id" to callbackQueryId, "text" to text))
    }

    fun getUpdates(offset: Long?): List<TelegramUpdate> {
        val body =
            buildMap<String, Any> {
                if (offset != null) put("offset", offset)
                put("timeout", config.pollTimeout.toSeconds())
                put("allowed_updates", listOf("message", "callback_query"))
            }
        return call("getUpdates", body)
            .path("result")
            .asSequence()
            .map(::toUpdate)
            .toList()
    }

    private fun toUpdate(node: JsonNode): TelegramUpdate {
        val callback = node.path("callback_query")
        val message = if (callback.isMissingNode) node.path("message") else callback.path("message")
        val chat = message.path("chat").path("id")
        return TelegramUpdate(
            updateId = node.path("update_id").asLong(),
            chatId = if (chat.isMissingNode || chat.isNull) null else chat.asString(),
            text =
                node
                    .path("message")
                    .path("text")
                    .takeIf { it.isString }
                    ?.asString(),
            callbackQueryId = callback.path("id").takeIf { it.isString }?.asString(),
            callbackData = callback.path("data").takeIf { it.isString }?.asString(),
        )
    }

    private fun call(
        method: String,
        body: Map<String, Any>,
    ): JsonNode {
        check(enabled) { "Telegram is not configured" }
        val response = post(method, body)
        if (!response.path("ok").asBoolean(false)) {
            throw TelegramException("Telegram $method rejected: ${response.path("description").asString("")}")
        }
        return response
    }

    private fun post(
        method: String,
        body: Map<String, Any>,
    ): JsonNode =
        try {
            client
                .post()
                .uri("/bot{token}/{method}", config.botToken, method)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode::class.java)
        } catch (e: RestClientException) {
            throw TelegramException("Telegram $method failed: ${redact(e.message)}", redacted(e))
        } ?: throw TelegramException("Telegram $method returned no body")

    /** [e] with its stack trace for the logs, but its message redacted and without its causes, which may repeat the URL. */
    private fun redacted(e: RestClientException): Throwable =
        RestClientException("${e.javaClass.simpleName}: ${redact(e.message)}").apply { stackTrace = e.stackTrace }

    /**
     * Error messages of the HTTP client contain the request URL, where the token appears
     * path-encoded (`123%3Aabc`); the secret half after the colon is removed in every form.
     */
    private fun redact(text: String?): String {
        val token = config.botToken
        val forms = listOf(token, UriUtils.encodePathSegment(token, Charsets.UTF_8), token.substringAfter(':'))
        return forms.filter { it.length >= MIN_REDACT_LENGTH }.fold(text.orEmpty()) { acc, form -> acc.replace(form, "***") }
    }

    private companion object {
        /** Shorter fragments would blank out ordinary words of the message. */
        const val MIN_REDACT_LENGTH = 6
        val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)

        /** How much longer than the long poll a response may take before the read times out. */
        val READ_MARGIN: Duration = Duration.ofSeconds(20)
    }
}
