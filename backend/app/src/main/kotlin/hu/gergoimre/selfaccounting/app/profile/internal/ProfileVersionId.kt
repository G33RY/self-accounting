package hu.gergoimre.selfaccounting.app.profile.internal

import hu.gergoimre.platform.core.id.Identifier
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import java.util.UUID

/** A stored version of the taxpayer profile. */
@JvmInline
value class ProfileVersionId(
    override val value: UUID,
) : Identifier {
    override fun toString(): String = value.toString()

    companion object {
        /** Version numbers are unique and never reused, so the id derives from the number. */
        fun of(version: Int) = ProfileVersionId(Ids.of("profile-version", version.toString()))
    }
}
