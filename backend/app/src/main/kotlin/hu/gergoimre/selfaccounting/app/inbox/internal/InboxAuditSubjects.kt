package hu.gergoimre.selfaccounting.app.inbox.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.inbox.api.AlertId
import hu.gergoimre.selfaccounting.app.inbox.api.QuestionId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names an alert or a question in the audit log by its text, and a question's answer by the option chosen. */
@Component
class InboxAuditSubjects(
    private val alerts: AlertRepository,
    private val questions: QuestionRepository,
) : AuditSubjects {
    override val types = setOf(ALERT, QUESTION)

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> {
        val ids = refs.mapNotNull(Ids::parseOrNull)
        return when (type) {
            ALERT -> {
                alerts.findAll(ids.map(::AlertId)).associate { alert ->
                    alert.id.toString() to AuditSubject(Catalog.text("audit.subject.alert", "text" to alert.text))
                }
            }

            else -> {
                questions.findAll(ids.map(::QuestionId)).associate { question ->
                    question.id.toString() to
                        AuditSubject(
                            Catalog.text("audit.subject.question", "text" to question.text),
                            mapOf("answer" to question.options.associate { it.value to it.label }),
                        )
                }
            }
        }
    }

    private companion object {
        const val ALERT = "alert"
        const val QUESTION = "question"
    }
}
