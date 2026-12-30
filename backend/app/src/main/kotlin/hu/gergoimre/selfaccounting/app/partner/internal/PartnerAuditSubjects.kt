package hu.gergoimre.selfaccounting.app.partner.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.partner.api.PartnerId
import hu.gergoimre.selfaccounting.app.platform.common.Ids
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names a partner in the audit log by its name; a merged one as the partner it became part of. */
@Component
class PartnerAuditSubjects(
    private val partners: PartnerRepository,
) : AuditSubjects {
    override val types = setOf(PartnerMergeSuggestions.SUBJECT)

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> =
        partners.findAll(refs.mapNotNull(Ids::parseOrNull).map(::PartnerId)).associate { row ->
            row.id.toString() to AuditSubject(Catalog.text("audit.subject.partner", "partner" to row.displayName))
        }
}
