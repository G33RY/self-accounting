package hu.gergoimre.selfaccounting.app.inbox.events

import hu.gergoimre.platform.core.event.DomainEvent
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import java.time.Instant
import java.util.UUID

/** Published with the stored answer; the module that asked reacts to its own question kinds. */
data class QuestionAnswered(
    val questionId: QuestionId,
    val kind: String,
    val subjectId: UUID?,
    val answer: String,
    val actor: String,
    override val eventId: UUID,
    override val occurredAt: Instant,
    override val version: Int = 1,
) : DomainEvent
