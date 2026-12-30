package hu.gergoimre.selfaccounting.app.audit.internal

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** An audit log entry. */
@JvmInline
value class AuditEntryId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
