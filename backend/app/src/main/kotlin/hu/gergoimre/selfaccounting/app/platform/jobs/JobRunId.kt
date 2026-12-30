package hu.gergoimre.selfaccounting.app.platform.jobs

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** One run of a background job. */
@JvmInline
value class JobRunId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
