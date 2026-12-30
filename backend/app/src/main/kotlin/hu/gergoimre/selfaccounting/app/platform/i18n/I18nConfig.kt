package hu.gergoimre.selfaccounting.app.platform.i18n

import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.core.Issue
import hu.gergoimre.selfaccounting.core.Text
import io.swagger.v3.oas.annotations.media.Schema
import org.springdoc.core.utils.SpringDocUtils
import org.springframework.context.MessageSource
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.converter.HttpMessageConverters
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.web.servlet.LocaleResolver
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.ser.std.StdSerializer

/**
 * A module's own types that carry owner-facing texts and are rendered on the API like [Text]: it
 * adds their serializers to the API converter's module.
 */
fun interface OwnerTextSerializers {
    fun addTo(
        module: SimpleModule,
        messages: Messages,
    )
}

/**
 * Owner-facing texts on the API are rendered in the request's Accept-Language (English unless it
 * asks for Hungarian). Only the API's JSON converter renders: the shared [JsonMapper] that writes
 * jsonb columns keeps a text as key, parameters and English, so it can be shown in any language
 * later.
 */
@Configuration
class I18nConfig(
    private val jsonMapper: JsonMapper,
    private val messages: Messages,
    private val moduleSerializers: List<OwnerTextSerializers>,
) : WebMvcConfigurer {
    init {
        SpringDocUtils.getConfig().replaceWithClass(Text::class.java, TextView::class.java)
        SpringDocUtils.getConfig().replaceWithClass(Issue::class.java, IssueView::class.java)
    }

    @Bean
    fun messageSource(): MessageSource = Catalog.source

    @Bean
    fun localeResolver(): LocaleResolver =
        AcceptHeaderLocaleResolver().apply {
            supportedLocales = Language.entries.map { it.locale }
            setDefaultLocale(Language.DEFAULT.locale)
        }

    /** Runs after Boot's own converter setup, so this JSON converter replaces the default one. */
    override fun configureMessageConverters(builder: HttpMessageConverters.ServerBuilder) {
        val module =
            SimpleModule("owner-texts")
                .addSerializer(Text::class.java, TextSerializer(messages))
                .addSerializer(Issue::class.java, IssueSerializer(messages))
        moduleSerializers.forEach { it.addTo(module, messages) }
        builder.withJsonConverter(JacksonJsonHttpMessageConverter(jsonMapper.rebuild().addModule(module).build()))
    }

    private class TextSerializer(
        private val messages: Messages,
    ) : StdSerializer<Text>(Text::class.java) {
        override fun serialize(
            value: Text,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            gen.writeStartObject()
            gen.writeStringProperty("key", value.key)
            gen.writePOJOProperty("params", wireParams(value.params))
            gen.writeStringProperty("message", messages.forRequest(value))
            gen.writeEndObject()
        }
    }

    private class IssueSerializer(
        private val messages: Messages,
    ) : StdSerializer<Issue>(Issue::class.java) {
        override fun serialize(
            value: Issue,
            gen: JsonGenerator,
            ctxt: SerializationContext,
        ) {
            gen.writeStartObject()
            gen.writeStringProperty("code", value.code)
            gen.writeStringProperty("key", value.catalogKey)
            gen.writePOJOProperty("params", wireParams(value.params))
            gen.writeStringProperty("message", messages.forRequest(value.asText()))
            gen.writeBooleanProperty("blocking", value.blocking)
            gen.writeEndObject()
        }
    }
}

@Schema(name = "Text", description = "An owner-facing text, rendered in the request's Accept-Language (en default, hu).")
data class TextView(
    @field:Schema(description = "Catalog key; stable") val key: String,
    @field:Schema(
        description = "Named, language-neutral parameters (plain decimals, ISO dates, codes); a param named …Ids is an array of ids",
    ) val params: Map<String, Any>,
    @field:Schema(description = "The rendered text") val message: String,
)

@Schema(name = "Issue", description = "A problem found while computing; blocking ones stop the filing.")
data class IssueView(
    @field:Schema(description = "Stable machine code") val code: String,
    @field:Schema(description = "Catalog key of the message") val key: String,
    @field:Schema(
        description = "Named, language-neutral parameters (plain decimals, ISO dates, codes); a param named …Ids is an array of ids",
    ) val params: Map<String, Any>,
    @field:Schema(description = "The message, rendered in the request's Accept-Language") val message: String,
    val blocking: Boolean,
)

/**
 * A text's params as the API sends them: strings, except that a param named `…Ids` (e.g.
 * `invoiceIds`, a comma-separated list of ids) is sent as an array of ids for links.
 */
fun wireParams(params: Map<String, String>): Map<String, Any> =
    params.mapValues { (name, value) ->
        if (name.endsWith("Ids")) value.split(',').mapNotNull { Ids.parseOrNull(it.trim())?.toString() } else value
    }

/** The problem property with an error's text parameters, as [wireParams] makes them. */
const val ERROR_PARAMS = "params"

/** The text parameters [wireParams] put on the wire, back as the catalog renders them. */
fun textParams(properties: Map<String, Any?>): Map<String, String> =
    when (val params = properties[ERROR_PARAMS]) {
        is Map<*, *> -> {
            params.entries.associate { (name, value) ->
                name.toString() to if (value is Collection<*>) value.joinToString(",") else value.toString()
            }
        }

        else -> {
            emptyMap()
        }
    }

/** The catalog key of an issue's message. */
val Issue.catalogKey: String get() = Issue.CATALOG_PREFIX + key
