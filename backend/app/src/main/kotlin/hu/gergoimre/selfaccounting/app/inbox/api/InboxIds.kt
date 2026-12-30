package hu.gergoimre.selfaccounting.app.inbox.api

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** An alert shown to the owner. */
@JvmInline
value class AlertId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}

/** A question to the owner. */
@JvmInline
value class QuestionId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}

/** A message to the owner on a channel. */
@JvmInline
value class NotificationId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
