package hu.gergoimre.selfaccounting.app.invoice.internal

import hu.gergoimre.selfaccounting.app.invoice.api.CheckLevel
import hu.gergoimre.selfaccounting.app.invoice.api.InvoiceCheck
import hu.gergoimre.selfaccounting.app.platform.i18n.Messages
import hu.gergoimre.selfaccounting.app.platform.i18n.OwnerTextSerializers
import hu.gergoimre.selfaccounting.app.platform.i18n.wireParams
import io.swagger.v3.oas.annotations.media.Schema
import org.springdoc.core.utils.SpringDocUtils
import org.springframework.stereotype.Component
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.ser.std.StdSerializer

/** An invoice check on the API: its message flattened next to the field, code and level, in the request's language. */
@Component
class InvoiceCheckJson : OwnerTextSerializers {
    init {
        SpringDocUtils.getConfig().replaceWithClass(InvoiceCheck::class.java, InvoiceCheckView::class.java)
    }

    override fun addTo(
        module: SimpleModule,
        messages: Messages,
    ) {
        module.addSerializer(InvoiceCheck::class.java, InvoiceCheckSerializer(messages))
    }
}

private class InvoiceCheckSerializer(
    private val messages: Messages,
) : StdSerializer<InvoiceCheck>(InvoiceCheck::class.java) {
    override fun serialize(
        value: InvoiceCheck,
        gen: JsonGenerator,
        ctxt: SerializationContext,
    ) {
        gen.writeStartObject()
        gen.writeStringProperty("field", value.field)
        gen.writeStringProperty("code", value.code)
        gen.writeStringProperty("level", value.level.name)
        gen.writeBooleanProperty("blocking", value.level == CheckLevel.BLOCKING)
        gen.writeStringProperty("key", value.message.key)
        gen.writePOJOProperty("params", wireParams(value.message.params))
        gen.writeStringProperty("message", messages.forRequest(value.message))
        gen.writeEndObject()
    }
}

@Schema(name = "InvoiceCheck", description = "One automatic check of an invoice's data")
data class InvoiceCheckView(
    @field:Schema(description = "The field it is about (lines[<0-based index>].<part> for a line); null for the whole invoice") val field:
        String?,
    @field:Schema(description = "Stable check code") val code: String,
    val level: CheckLevel,
    @field:Schema(description = "True when it stops a confirm (unless overridden with a reason)") val blocking: Boolean,
    @field:Schema(description = "Catalog key of the message") val key: String,
    @field:Schema(
        description = "Named, language-neutral parameters (plain decimals, ISO dates, codes); a param named …Ids is an array of ids",
    ) val params: Map<String, Any>,
    @field:Schema(description = "The finding, rendered in the request's Accept-Language") val message: String,
)
