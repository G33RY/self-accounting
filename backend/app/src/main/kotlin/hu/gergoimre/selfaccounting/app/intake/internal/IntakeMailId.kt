package hu.gergoimre.selfaccounting.app.intake.internal

import hu.gergoimre.platform.core.id.Identifier
import java.util.UUID

/** A delivered mail; derived from the Worker's intake key, so a re-delivery is the same mail. */
@JvmInline
value class IntakeMailId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()
}
