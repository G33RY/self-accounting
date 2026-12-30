package hu.gergoimre.selfaccounting.app.platform.common

import org.springframework.stereotype.Component
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper

/** The one JSON mapper for jsonb columns, so stored JSON matches what the API serves. */
@Component
class Json(
    val mapper: JsonMapper,
) {
    fun write(value: Any?): String = mapper.writeValueAsString(value)

    fun <T> read(
        text: String,
        type: Class<T>,
    ): T = mapper.readValue(text, type)

    fun <T> read(
        text: String,
        type: TypeReference<T>,
    ): T = mapper.readValue(text, type)

    final inline fun <reified T> read(text: String): T = mapper.readValue(text, object : TypeReference<T>() {})
}
