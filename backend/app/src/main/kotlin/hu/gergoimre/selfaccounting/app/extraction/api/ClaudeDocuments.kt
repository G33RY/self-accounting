package hu.gergoimre.selfaccounting.app.extraction.api

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.Base64PdfSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.DocumentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolChoiceAuto
import com.anthropic.models.messages.ToolUseBlock
import hu.gergoimre.selfaccounting.app.document.api.FileTypes
import hu.gergoimre.selfaccounting.app.extraction.internal.ClaudeImage
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.config.AppProperties
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import java.util.Base64

/**
 * Claude reads one document (a PDF, or an image scaled by [ClaudeImage]) and answers through one tool
 * call whose input schema is the field list, so the answer is structured JSON. Claude only reads;
 * every decision happens in code.
 *
 * The tool choice is "auto": current models reject a forced tool choice ("tool"/"any") with 400.
 * The instruction asks for the tool, and an answer without the tool call is asked once more before
 * it counts as a failed reading.
 */
@Component
class ClaudeDocuments(
    props: AppProperties,
) {
    private val config = props.anthropic
    val enabled: Boolean get() = config.enabled

    private val client: AnthropicClient? by lazy {
        if (!config.enabled) {
            null
        } else {
            AnthropicOkHttpClient
                .builder()
                .apiKey(config.apiKey)
                .timeout(config.timeout)
                .maxRetries(2)
                .build()
        }
    }

    /** The tool call's input; [ExtractionException] when reading is off, Claude fails, or it never calls [tool]. */
    fun read(
        bytes: ByteArray,
        mimeType: String,
        system: String,
        tool: Tool,
        instruction: String,
    ): Map<String, Any?> {
        val anthropic = client ?: throw ExtractionException("PDF reading is not set up (the Anthropic API key is missing)")
        val params =
            MessageCreateParams
                .builder()
                .model(config.model)
                .maxTokens(MAX_TOKENS)
                .system(system)
                .addTool(tool)
                .toolChoice(ToolChoiceAuto.builder().disableParallelToolUse(true).build())
                .addUserMessageOfContentBlockParams(listOf(fileBlock(bytes, mimeType), ContentBlockParam.ofText(instruction)))
                .build()
        return toolUse(anthropic, params, tool)._input().convert(MAP_TYPE) ?: throw ExtractionException("Empty tool input")
    }

    /**
     * Claude's tool input as [type]; [ExtractionException] when it does not match the tool's schema
     * (Jackson's own failure, or an argument a field rejects).
     */
    fun <T> toolInput(
        json: Json,
        input: Map<String, Any?>,
        type: Class<T>,
    ): T =
        try {
            json.mapper.convertValue(input, type)
        } catch (e: JacksonException) {
            throw schemaMismatch(e)
        } catch (e: IllegalArgumentException) {
            throw schemaMismatch(e)
        }

    private fun schemaMismatch(e: RuntimeException) = ExtractionException("Tool input does not match the schema: ${e.message}", e)

    private fun fileBlock(
        bytes: ByteArray,
        mimeType: String,
    ): ContentBlockParam =
        if (mimeType == FileTypes.PDF) {
            val data = Base64.getEncoder().encodeToString(bytes)
            ContentBlockParam.ofDocument(DocumentBlockParam.builder().source(Base64PdfSource.builder().data(data).build()).build())
        } else {
            val image = ClaudeImage.prepare(bytes, mimeType)
            val data = Base64.getEncoder().encodeToString(image.bytes)
            ContentBlockParam.ofImage(
                Base64ImageSource
                    .builder()
                    .data(data)
                    .mediaType(Base64ImageSource.MediaType.of(image.mimeType))
                    .build(),
            )
        }

    /** Claude's call of [tool], asked for again once when the answer has none. */
    private fun toolUse(
        anthropic: AnthropicClient,
        params: MessageCreateParams,
        tool: Tool,
    ): ToolUseBlock =
        (1..TOOL_ATTEMPTS).firstNotNullOfOrNull {
            val message =
                try {
                    anthropic.messages().create(params)
                } catch (e: AnthropicException) {
                    throw ExtractionException("Claude request failed: ${e.javaClass.simpleName}: ${e.message}", e)
                }
            message.content().firstNotNullOfOrNull { block -> block.toolUse().orElse(null) }
        } ?: throw ExtractionException("Claude did not answer with the ${tool.name()} tool ($TOOL_ATTEMPTS attempts)")

    companion object {
        private const val TOOL_ATTEMPTS = 2
        private const val MAX_TOKENS = 8192L
        private val MAP_TYPE = object : com.fasterxml.jackson.core.type.TypeReference<Map<String, Any?>>() {}
    }
}
