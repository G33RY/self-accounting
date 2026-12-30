package hu.gergoimre.selfaccounting.app.platform.config

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import hu.gergoimre.platform.core.money.Money
import io.swagger.v3.oas.annotations.media.Schema
import org.springdoc.core.customizers.PropertyCustomizer
import org.springdoc.core.utils.SpringDocUtils
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * A null field is written as null, not left out (docs/spring-platform-adoption.md D4, §4.9): the
 * OpenAPI schema and the frontend's types name every field. platform-web's own customizer writes
 * only non-null fields and wins over `spring.jackson.default-property-inclusion`; this bean replaces
 * it by its name, the library's documented override. Its other two settings (ISO dates, unknown
 * properties ignored) are Boot's defaults already.
 */
@Configuration
class JsonConfig {
    init {
        // platform-web writes Money itself (MoneyJacksonModule); the OpenAPI document shows that shape.
        SpringDocUtils.getConfig().replaceWithClass(Money::class.java, MoneyView::class.java)
    }

    @Bean
    fun platformJacksonCustomizer() =
        JsonMapperBuilderCustomizer { builder ->
            builder.changeDefaultPropertyInclusion { it.withValueInclusion(JsonInclude.Include.ALWAYS) }
        }

    /**
     * A decimal marked `@JsonFormat(shape = STRING)` (an invoice's own-currency amounts, D11) is
     * written as exact text; springdoc reads only the Kotlin type, so the document says so here.
     */
    @Bean
    fun decimalTextSchema() =
        PropertyCustomizer { property, type ->
            val asText = type.ctxAnnotations.orEmpty().any { it is JsonFormat && it.shape == JsonFormat.Shape.STRING }
            if (asText && property.types.orEmpty().contains("number")) {
                property.types = property.types.map { if (it == "number") "string" else it }.toSet()
                property.format = "decimal"
            }
            property
        }
}

/** How platform-web's MoneyJacksonModule writes and reads [Money] (D11), for the OpenAPI document only. */
@Schema(name = "Money", description = "An amount in a currency, exact: the amount is decimal text, never a JSON number.")
private data class MoneyView(
    @field:Schema(description = "The exact decimal amount, e.g. \"36000.00\"", example = "36000.00") val amount: String,
    @field:Schema(description = "ISO 4217 code, e.g. HUF", example = "HUF") val currency: String,
)
