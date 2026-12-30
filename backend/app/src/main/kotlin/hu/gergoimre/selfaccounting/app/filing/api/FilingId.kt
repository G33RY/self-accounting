package hu.gergoimre.selfaccounting.app.filing.api

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** One version of a return for a period. */
@JvmInline
value class FilingId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
