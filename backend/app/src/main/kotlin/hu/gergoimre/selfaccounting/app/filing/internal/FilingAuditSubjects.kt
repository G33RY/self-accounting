package hu.gergoimre.selfaccounting.app.filing.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.filing.api.FilingId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names a return in the audit log by its kind, period and version. */
@Component
class FilingAuditSubjects(
    private val filings: FilingRepository,
) : AuditSubjects {
    override val types = setOf("filing")

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> =
        filings.findAll(refs.mapNotNull(Ids::parseOrNull).map(::FilingId)).associate { filing ->
            filing.id.toString() to AuditSubject(Catalog.text("audit.subject.filing", filing.labelParams("version" to filing.version)))
        }
}
