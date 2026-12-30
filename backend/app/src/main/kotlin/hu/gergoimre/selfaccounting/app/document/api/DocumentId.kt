package hu.gergoimre.selfaccounting.app.document.api

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** A stored document (an invoice PDF, a bank statement, a receipt). */
@JvmInline
value class DocumentId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
