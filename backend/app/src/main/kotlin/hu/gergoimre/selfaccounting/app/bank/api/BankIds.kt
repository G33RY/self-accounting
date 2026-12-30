package hu.gergoimre.selfaccounting.app.bank.api

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** A bank account the owner imports statements of. */
@JvmInline
value class BankAccountId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}

/** One imported statement file. */
@JvmInline
value class BankImportId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}

/** A booked bank transaction. */
@JvmInline
value class BankTransactionId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
