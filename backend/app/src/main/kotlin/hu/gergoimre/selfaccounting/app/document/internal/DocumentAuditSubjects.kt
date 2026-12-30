package hu.gergoimre.selfaccounting.app.document.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.document.api.DocumentId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names a document in the audit log by its file name and the day it arrived. */
@Component
class DocumentAuditSubjects(
    private val documents: DocumentRepository,
) : AuditSubjects {
    override val types = setOf("document")

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> =
        documents.findAll(refs.mapNotNull(Ids::parseOrNull).map(::DocumentId)).associate { document ->
            document.id.toString() to
                AuditSubject(
                    Catalog.text(
                        "audit.subject.document",
                        "file" to (document.fileName?.takeIf { it.isNotBlank() } ?: Catalog.text("audit.subject.noFileName")),
                        "date" to document.receivedAt.toLocalDate(),
                    ),
                )
        }
}
