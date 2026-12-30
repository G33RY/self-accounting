package hu.gergoimre.selfaccounting.app.partner.api

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** A partner: one legal or natural person the owner deals with. */
@JvmInline
value class PartnerId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
