package hu.gergoimre.selfaccounting.app.profile.internal

import hu.gergoimre.selfaccounting.app.audit.api.AuditSubject
import hu.gergoimre.selfaccounting.app.audit.api.AuditSubjects
import hu.gergoimre.selfaccounting.app.platform.i18n.Catalog
import org.springframework.stereotype.Component

/** Names a profile version in the audit log by its number. */
@Component
class ProfileAuditSubjects(
    private val versions: ProfileVersionRepository,
) : AuditSubjects {
    override val types = setOf("profile_version")

    override fun subjects(
        type: String,
        refs: Set<String>,
    ): Map<String, AuditSubject> =
        versions
            .all()
            .map { ProfileVersionId.of(it.version).toString() to it.version }
            .filter { (ref, _) -> ref in refs }
            .associate { (ref, version) -> ref to AuditSubject(Catalog.text("audit.subject.profile_version", "version" to version)) }
}
