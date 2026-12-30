package hu.gergoimre.selfaccounting.app.invoice.api

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** A stored invoice. */
@JvmInline
value class InvoiceId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}

/** A re-extraction's proposal for an invoice. */
@JvmInline
value class InvoiceProposalId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
